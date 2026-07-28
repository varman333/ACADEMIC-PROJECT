import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferStrategy;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * THE LAST SIGNAL
 * A 2D offline adventure game built with pure java.awt (no Swing, no images,
 * no external engine). Guide a small robot across a damaged planet,
 * collect energy signals, avoid hazards, and repair communication towers
 * to restore each region and unlock the next.
 *
 * Controls:
 *   Arrow keys / WASD - move
 *   E                 - hold near a tower to repair it
 *   R                 - restart after Game Over / Win
 *   ESC               - quit
 *
 * Compile:  javac LastSignal.java
 * Run:      java LastSignal
 */
public class LastSignal extends Canvas implements Runnable, KeyListener {

    static final int WIDTH = 900;
    static final int HEIGHT = 600;
    static final int HUD_HEIGHT = 46;
    static final int TARGET_FPS = 60;

    private Thread gameThread;
    private volatile boolean running = false;
    private final boolean[] keys = new boolean[256];

    private enum State { PLAYING, LEVEL_TRANSITION, GAME_OVER, WIN }
    private State state = State.PLAYING;

    private Player player;
    private List<Level> levels;
    private int currentLevelIndex;
    private Level level;

    private long frameCount = 0;
    private String message = "";
    private int messageTimer = 0;
    private int transitionTimer = 0;

    // ---------------------------------------------------------------
    // Entities
    // ---------------------------------------------------------------

    static class Rock {
        int x, y, w, h;
        Rock(int x, int y, int w, int h) { this.x = x; this.y = y; this.w = w; this.h = h; }
        Rectangle bounds() { return new Rectangle(x, y, w, h); }
    }

    static class Hazard {
        int x, y, w, h;
        Hazard(int x, int y, int w, int h) { this.x = x; this.y = y; this.w = w; this.h = h; }
        Rectangle bounds() { return new Rectangle(x, y, w, h); }
    }

    static class Signal {
        int x, y;
        boolean collected = false;
        Signal(int x, int y) { this.x = x; this.y = y; }
    }

    /** Patrols back and forth, then actively chases the player if they stray too close. */
    static class Drone {
        double x, y;
        double patrolMinX, patrolMaxX;
        int w = 32, h = 22;
        double patrolSpeed = 1.6;
        double chaseSpeed;
        int dir = 1;
        boolean chasing = false;

        Drone(double x, double y, double patrolMinX, double patrolMaxX, double chaseSpeed) {
            this.x = x;
            this.y = y;
            this.patrolMinX = patrolMinX;
            this.patrolMaxX = patrolMaxX;
            this.chaseSpeed = chaseSpeed;
        }

        Rectangle bounds() { return new Rectangle((int) x, (int) y, w, h); }
        double centerX() { return x + w / 2.0; }
        double centerY() { return y + h / 2.0; }
    }

    /** Stationary, but periodically fires an aimed projectile at the player when in range. */
    static class Turret {
        int x, y;
        int fireInterval;
        int range;
        int cooldown;

        Turret(int x, int y, int fireInterval, int range) {
            this.x = x;
            this.y = y;
            this.fireInterval = fireInterval;
            this.range = range;
            this.cooldown = fireInterval / 2;
        }
    }

    static class Projectile {
        double x, y, vx, vy;
        int r = 6;
        Projectile(double x, double y, double vx, double vy) { this.x = x; this.y = y; this.vx = vx; this.vy = vy; }
        Rectangle bounds() { return new Rectangle((int) (x - r), (int) (y - r), r * 2, r * 2); }
    }

    /** A floor tile that telegraphs with a warning flash before becoming damaging, then resets. */
    static class Trap {
        int x, y, w, h;
        int timer;
        int cycleLength, warnStart, activeStart, activeEnd;

        Trap(int x, int y, int w, int h, int cycleLength, int warnStart, int activeStart, int activeEnd) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            this.cycleLength = cycleLength;
            this.warnStart = warnStart;
            this.activeStart = activeStart;
            this.activeEnd = activeEnd;
            this.timer = (int) (Math.random() * cycleLength); // stagger so traps don't all sync up
        }

        boolean isActive() { int t = timer % cycleLength; return t >= activeStart && t < activeEnd; }
        boolean isWarning() { int t = timer % cycleLength; return t >= warnStart && t < activeStart; }
        Rectangle bounds() { return new Rectangle(x, y, w, h); }
    }

    static class Tower {
        int x, y, w = 42, h = 90;
        boolean repaired = false;
        double progress = 0;
        int required;
        Tower(int x, int y, int required) { this.x = x; this.y = y; this.required = required; }
        Rectangle bounds() { return new Rectangle(x, y, w, h); }
        int centerX() { return x + w / 2; }
        int centerY() { return y + h / 2; }
    }

    static class Level {
        String name;
        List<Rock> rocks = new ArrayList<>();
        List<Hazard> hazards = new ArrayList<>();
        List<Signal> signals = new ArrayList<>();
        List<Drone> drones = new ArrayList<>();
        List<Turret> turrets = new ArrayList<>();
        List<Projectile> projectiles = new ArrayList<>();
        List<Trap> traps = new ArrayList<>();
        Tower tower;
        Color bgDamaged;
        Color bgRestored;
        double restoreBlend = 0; // 0 = damaged, 1 = fully restored
    }

    static class Player {
        double x, y;
        int w = 26, h = 26;
        double speed = 3.2;
        int energy = 100;
        int signalsCollected = 0;
        int invulnerable = 0;
        int bob = 0;

        Rectangle bounds() { return new Rectangle((int) x, (int) y, w, h); }
    }

    // ---------------------------------------------------------------
    // Setup
    // ---------------------------------------------------------------

    public LastSignal() {
        setPreferredSize(new Dimension(WIDTH, HEIGHT));
        setFocusable(true);
        setBackground(Color.BLACK);
        addKeyListener(this);
        initGame();
    }

    private void initGame() {
        player = new Player();
        player.x = 50;
        player.y = 300;
        player.energy = 100;
        player.signalsCollected = 0;

        levels = new ArrayList<>();
        levels.add(buildLevel1());
        levels.add(buildLevel2());
        levels.add(buildLevel3());
        currentLevelIndex = 0;
        level = levels.get(currentLevelIndex);
        state = State.PLAYING;
        setMessage("Explore the wastelands. Watch for drones, turrets, and pulse traps.", 240);
    }

    private Level buildLevel1() {
        Level lv = new Level();
        lv.name = "The Wastelands";
        lv.bgDamaged = new Color(58, 48, 40);
        lv.bgRestored = new Color(64, 110, 72);
        lv.rocks.add(new Rock(180, 90, 60, 40));
        lv.rocks.add(new Rock(320, 300, 80, 50));
        lv.rocks.add(new Rock(500, 150, 50, 90));
        lv.rocks.add(new Rock(260, 450, 100, 40));
        lv.rocks.add(new Rock(620, 400, 60, 60));
        lv.hazards.add(new Hazard(400, 200, 40, 40));
        lv.hazards.add(new Hazard(560, 300, 40, 40));
        lv.hazards.add(new Hazard(240, 220, 40, 40));
        lv.signals.add(new Signal(150, 150));
        lv.signals.add(new Signal(420, 100));
        lv.signals.add(new Signal(700, 200));
        lv.signals.add(new Signal(600, 500));
        lv.signals.add(new Signal(350, 500));
        lv.signals.add(new Signal(120, 480));
        lv.drones.add(new Drone(300, 350, 260, 430, 2.6));
        lv.traps.add(new Trap(520, 350, 60, 60, 210, 130, 160, 195));
        lv.tower = new Tower(WIDTH - 110, HEIGHT / 2 - 45, 3);
        return lv;
    }

    private Level buildLevel2() {
        Level lv = new Level();
        lv.name = "Ashen Ridge";
        lv.bgDamaged = new Color(48, 48, 55);
        lv.bgRestored = new Color(58, 92, 128);
        lv.rocks.add(new Rock(150, 120, 70, 40));
        lv.rocks.add(new Rock(300, 80, 40, 100));
        lv.rocks.add(new Rock(420, 300, 90, 40));
        lv.rocks.add(new Rock(600, 120, 50, 70));
        lv.rocks.add(new Rock(250, 400, 60, 60));
        lv.rocks.add(new Rock(500, 450, 100, 40));
        lv.rocks.add(new Rock(680, 350, 50, 50));
        lv.hazards.add(new Hazard(220, 250, 40, 40));
        lv.hazards.add(new Hazard(380, 150, 40, 40));
        lv.hazards.add(new Hazard(520, 250, 40, 40));
        lv.hazards.add(new Hazard(620, 480, 40, 40));
        lv.signals.add(new Signal(100, 100));
        lv.signals.add(new Signal(350, 200));
        lv.signals.add(new Signal(480, 80));
        lv.signals.add(new Signal(700, 250));
        lv.signals.add(new Signal(150, 500));
        lv.signals.add(new Signal(400, 500));
        lv.signals.add(new Signal(600, 550));
        lv.signals.add(new Signal(760, 480));
        lv.drones.add(new Drone(180, 150, 130, 340, 3.0));
        lv.drones.add(new Drone(550, 420, 470, 700, 3.0));
        lv.turrets.add(new Turret(WIDTH - 220, HEIGHT / 2, 130, 320));
        lv.traps.add(new Trap(300, 460, 70, 50, 190, 95, 125, 165));
        lv.traps.add(new Trap(600, 150, 70, 50, 220, 130, 165, 205));
        lv.tower = new Tower(WIDTH - 110, HEIGHT / 2 - 45, 4);
        return lv;
    }

    private Level buildLevel3() {
        Level lv = new Level();
        lv.name = "Silent Valley";
        lv.bgDamaged = new Color(38, 34, 50);
        lv.bgRestored = new Color(88, 148, 198);
        lv.rocks.add(new Rock(140, 100, 60, 60));
        lv.rocks.add(new Rock(280, 220, 90, 40));
        lv.rocks.add(new Rock(420, 90, 40, 110));
        lv.rocks.add(new Rock(540, 250, 70, 60));
        lv.rocks.add(new Rock(660, 130, 50, 90));
        lv.rocks.add(new Rock(220, 420, 80, 50));
        lv.rocks.add(new Rock(400, 460, 60, 60));
        lv.rocks.add(new Rock(600, 430, 90, 40));
        lv.hazards.add(new Hazard(200, 260, 40, 40));
        lv.hazards.add(new Hazard(360, 340, 40, 40));
        lv.hazards.add(new Hazard(480, 150, 40, 40));
        lv.hazards.add(new Hazard(620, 300, 40, 40));
        lv.hazards.add(new Hazard(720, 450, 40, 40));
        lv.signals.add(new Signal(90, 200));
        lv.signals.add(new Signal(250, 130));
        lv.signals.add(new Signal(470, 220));
        lv.signals.add(new Signal(600, 90));
        lv.signals.add(new Signal(760, 200));
        lv.signals.add(new Signal(140, 500));
        lv.signals.add(new Signal(320, 520));
        lv.signals.add(new Signal(500, 500));
        lv.signals.add(new Signal(700, 550));
        lv.signals.add(new Signal(780, 350));
        lv.drones.add(new Drone(160, 130, 110, 360, 3.6));
        lv.drones.add(new Drone(500, 380, 420, 680, 3.6));
        lv.drones.add(new Drone(700, 500, 630, 820, 3.6));
        lv.turrets.add(new Turret(430, 60, 105, 340));
        lv.turrets.add(new Turret(WIDTH - 220, HEIGHT / 2, 100, 360));
        lv.traps.add(new Trap(250, 260, 60, 60, 160, 70, 95, 130));
        lv.traps.add(new Trap(450, 460, 70, 50, 170, 80, 105, 140));
        lv.traps.add(new Trap(650, 250, 60, 60, 150, 65, 90, 125));
        lv.tower = new Tower(WIDTH - 110, HEIGHT / 2 - 45, 5);
        return lv;
    }

    private void setMessage(String msg, int frames) {
        message = msg;
        messageTimer = frames;
    }

    // ---------------------------------------------------------------
    // Game loop
    // ---------------------------------------------------------------

    public void start() {
        running = true;
        gameThread = new Thread(this, "LastSignal-GameLoop");
        gameThread.start();
    }

    @Override
    public void run() {
        // Wait until this Canvas actually has a native peer. Creating a
        // BufferStrategy too early throws IllegalStateException, which
        // used to kill this thread silently and left a blank black window.
        while (!isDisplayable()) {
            try {
                Thread.sleep(10);
            } catch (InterruptedException ignored) {
            }
        }
        while (getBufferStrategy() == null) {
            try {
                createBufferStrategy(2);
            } catch (IllegalStateException ex) {
                try {
                    Thread.sleep(10);
                } catch (InterruptedException ignored) {
                }
            }
        }
        requestFocusInWindow();

        long nsPerFrame = 1_000_000_000L / TARGET_FPS;
        long lastTime = System.nanoTime();

        while (running) {
            long now = System.nanoTime();

            try {
                update();
                render();
            } catch (Exception ex) {
                // Never fail silently again - print it so it shows up
                // in the console instead of just a frozen/black window.
                ex.printStackTrace();
            }

            long sleepNanos = nsPerFrame - (System.nanoTime() - now);
            if (sleepNanos > 0) {
                try {
                    Thread.sleep(sleepNanos / 1_000_000L, (int) (sleepNanos % 1_000_000L));
                } catch (InterruptedException ignored) {
                }
            }
            lastTime = now;
        }
    }

    private void update() {
        frameCount++;
        if (messageTimer > 0) messageTimer--;

        switch (state) {
            case PLAYING:
                updatePlaying();
                break;
            case LEVEL_TRANSITION:
                transitionTimer--;
                if (transitionTimer <= 0) {
                    advanceLevel();
                }
                break;
            case GAME_OVER:
            case WIN:
                if (keys[KeyEvent.VK_R]) {
                    initGame();
                }
                break;
        }
    }

    private void damagePlayer(int amount, String msg) {
        player.energy -= amount;
        player.invulnerable = 60;
        setMessage(msg, 90);
    }

    private void updatePlaying() {
        // --- restore visual blend ---
        if (level.tower.repaired && level.restoreBlend < 1.0) {
            level.restoreBlend = Math.min(1.0, level.restoreBlend + 0.01);
        }

        // --- movement ---
        double dx = 0, dy = 0;
        if (keys[KeyEvent.VK_LEFT] || keys[KeyEvent.VK_A]) dx -= player.speed;
        if (keys[KeyEvent.VK_RIGHT] || keys[KeyEvent.VK_D]) dx += player.speed;
        if (keys[KeyEvent.VK_UP] || keys[KeyEvent.VK_W]) dy -= player.speed;
        if (keys[KeyEvent.VK_DOWN] || keys[KeyEvent.VK_S]) dy += player.speed;

        if (dx != 0 || dy != 0) player.bob++;

        double newX = player.x + dx;
        double newY = player.y + dy;

        // boundaries (right edge open only once tower repaired)
        double maxX = level.tower.repaired ? WIDTH + 40 : WIDTH - player.w;
        if (newX < 0) newX = 0;
        if (newX > maxX) newX = maxX;
        if (newY < HUD_HEIGHT) newY = HUD_HEIGHT;
        if (newY > HEIGHT - player.h) newY = HEIGHT - player.h;

        Rectangle testX = new Rectangle((int) newX, (int) player.y, player.w, player.h);
        Rectangle testY = new Rectangle((int) player.x, (int) newY, player.w, player.h);
        boolean blockedX = false, blockedY = false;
        for (Rock r : level.rocks) {
            if (testX.intersects(r.bounds())) blockedX = true;
            if (testY.intersects(r.bounds())) blockedY = true;
        }
        if (!blockedX) player.x = newX;
        if (!blockedY) player.y = newY;

        // --- hazards ---
        if (player.invulnerable > 0) player.invulnerable--;
        Rectangle pBounds = player.bounds();
        if (player.invulnerable == 0) {
            for (Hazard hz : level.hazards) {
                if (pBounds.intersects(hz.bounds())) {
                    damagePlayer(25, "Hit a hazard! -25 energy");
                    break;
                }
            }
        }

        // --- sentry drones: patrol, then chase the player if close enough ---
        for (Drone d : level.drones) {
            double ddx = player.x + player.w / 2.0 - d.centerX();
            double ddy = player.y + player.h / 2.0 - d.centerY();
            double dist = Math.sqrt(ddx * ddx + ddy * ddy);
            if (dist < 170) d.chasing = true;
            else if (dist > 260) d.chasing = false;

            if (d.chasing) {
                double ang = Math.atan2(ddy, ddx);
                d.x += Math.cos(ang) * d.chaseSpeed;
                d.y += Math.sin(ang) * d.chaseSpeed;
            } else {
                d.x += d.dir * d.patrolSpeed;
                if (d.x < d.patrolMinX) { d.x = d.patrolMinX; d.dir = 1; }
                if (d.x > d.patrolMaxX) { d.x = d.patrolMaxX; d.dir = -1; }
            }

            if (player.invulnerable == 0 && pBounds.intersects(d.bounds())) {
                damagePlayer(20, "A sentry drone caught you! -20 energy");
            }
        }

        // --- turrets: fire an aimed projectile at the player periodically when in range ---
        for (Turret tu : level.turrets) {
            if (tu.cooldown > 0) tu.cooldown--;
            double tdx2 = player.x + player.w / 2.0 - tu.x;
            double tdy2 = player.y + player.h / 2.0 - tu.y;
            double dist = Math.sqrt(tdx2 * tdx2 + tdy2 * tdy2);
            if (tu.cooldown <= 0 && dist < tu.range && dist > 1) {
                double speed = 4.5;
                level.projectiles.add(new Projectile(tu.x, tu.y, tdx2 / dist * speed, tdy2 / dist * speed));
                tu.cooldown = tu.fireInterval;
            }
        }

        // --- projectiles: move, damage on hit, despawn off-screen ---
        Iterator<Projectile> pit = level.projectiles.iterator();
        while (pit.hasNext()) {
            Projectile p = pit.next();
            p.x += p.vx;
            p.y += p.vy;
            if (p.x < -30 || p.x > WIDTH + 60 || p.y < -30 || p.y > HEIGHT + 30) {
                pit.remove();
                continue;
            }
            if (player.invulnerable == 0 && pBounds.intersects(p.bounds())) {
                damagePlayer(15, "Turret hit you! -15 energy");
                pit.remove();
            }
        }

        // --- pulse traps: telegraph, then activate on a timed cycle ---
        for (Trap tr : level.traps) {
            tr.timer++;
            if (tr.isActive() && player.invulnerable == 0 && pBounds.intersects(tr.bounds())) {
                damagePlayer(30, "Trap triggered! -30 energy");
            }
        }

        // --- signals ---
        for (Signal s : level.signals) {
            if (!s.collected) {
                double ddx = (player.x + player.w / 2.0) - s.x;
                double ddy = (player.y + player.h / 2.0) - s.y;
                if (Math.sqrt(ddx * ddx + ddy * ddy) < 20) {
                    s.collected = true;
                    player.signalsCollected++;
                    player.energy = Math.min(100, player.energy + 15);
                    setMessage("Signal collected! +15 energy", 70);
                }
            }
        }

        // --- energy decay (survival pressure) ---
        if (frameCount % 40 == 0 && player.energy > 0) {
            player.energy -= 1;
        }
        if (player.energy <= 0) {
            player.energy = 0;
            state = State.GAME_OVER;
        }

        // --- tower repair ---
        Tower t = level.tower;
        if (!t.repaired) {
            double tdx = (player.x + player.w / 2.0) - t.centerX();
            double tdy = (player.y + player.h / 2.0) - t.centerY();
            boolean nearTower = Math.sqrt(tdx * tdx + tdy * tdy) < 90;
            if (nearTower && keys[KeyEvent.VK_E]) {
                t.progress += 1.1;
                if (t.progress >= 100) {
                    if (player.signalsCollected >= t.required) {
                        t.progress = 100;
                        t.repaired = true;
                        player.signalsCollected -= t.required;
                        setMessage("Tower repaired! The path east is open.", 160);
                    } else {
                        t.progress = 99;
                        setMessage("Not enough energy signals! Need " + (t.required - player.signalsCollected) + " more.", 60);
                    }
                }
            } else if (nearTower && !keys[KeyEvent.VK_E]) {
                // hold E steady near tower, do not decay progress to keep it approachable
            }
        }

        // --- level transition trigger ---
        if (t.repaired && player.x >= WIDTH - player.w) {
            if (currentLevelIndex >= levels.size() - 1) {
                state = State.WIN;
            } else {
                state = State.LEVEL_TRANSITION;
                transitionTimer = 60;
                setMessage("Entering next region...", 80);
            }
        }
    }

    private void advanceLevel() {
        currentLevelIndex++;
        level = levels.get(currentLevelIndex);
        player.x = 40;
        player.y = HEIGHT / 2.0;
        state = State.PLAYING;
        String hint = currentLevelIndex == 1 ? " A turret now guards the tower - stay on the move."
                : currentLevelIndex == 2 ? " Faster drones and tighter traps ahead. Be careful."
                : "";
        setMessage("Welcome to " + level.name + "." + hint, 180);
    }

    // ---------------------------------------------------------------
    // Rendering
    // ---------------------------------------------------------------

    private void render() {
        BufferStrategy bs = getBufferStrategy();
        if (bs == null) return;
        Graphics2D g = (Graphics2D) bs.getDrawGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        drawBackground(g);

        if (state == State.PLAYING || state == State.LEVEL_TRANSITION) {
            drawLevel(g);
            drawPlayer(g);
            drawHud(g);
            if (messageTimer > 0) drawMessage(g);
            if (state == State.LEVEL_TRANSITION) drawFade(g);
        } else if (state == State.GAME_OVER) {
            drawCenteredScreen(g, "SIGNAL LOST", new Color(180, 40, 40),
                    "Your robot ran out of energy.", "Press R to restart");
        } else if (state == State.WIN) {
            drawCenteredScreen(g, "PLANET RESTORED", new Color(60, 200, 120),
                    "All towers repaired. The last signal was heard.", "Press R to play again");
        }

        g.dispose();
        bs.show();
    }

    private void drawBackground(Graphics2D g) {
        Color bg;
        if (level != null) {
            bg = blend(level.bgDamaged, level.bgRestored, level.restoreBlend);
        } else {
            bg = Color.BLACK;
        }
        g.setColor(bg);
        g.fillRect(0, 0, WIDTH, HEIGHT);

        // faint star / dust texture for atmosphere
        g.setColor(new Color(255, 255, 255, 12));
        for (int i = 0; i < 40; i++) {
            int sx = (int) ((i * 137L + frameCount / 3) % WIDTH);
            int sy = (int) ((i * 71L) % HEIGHT);
            g.fillRect(sx, sy, 2, 2);
        }
    }

    private Color blend(Color a, Color b, double t) {
        int r = (int) (a.getRed() + (b.getRed() - a.getRed()) * t);
        int gg = (int) (a.getGreen() + (b.getGreen() - a.getGreen()) * t);
        int bl = (int) (a.getBlue() + (b.getBlue() - a.getBlue()) * t);
        return new Color(clamp(r), clamp(gg), clamp(bl));
    }

    private int clamp(int v) { return Math.max(0, Math.min(255, v)); }

    private void drawLevel(Graphics2D g) {
        // pulse traps (floor tiles, drawn first so other entities sit on top)
        for (Trap tr : level.traps) {
            if (tr.isActive()) {
                g.setColor(new Color(255, 60, 40, 210));
                g.fillRect(tr.x, tr.y, tr.w, tr.h);
                g.setColor(new Color(255, 180, 140, 120));
                g.fillOval(tr.x - 6, tr.y - 6, tr.w + 12, tr.h + 12);
            } else if (tr.isWarning()) {
                boolean flash = (frameCount / 6) % 2 == 0;
                g.setColor(flash ? new Color(255, 200, 60, 180) : new Color(255, 120, 40, 100));
                g.fillRect(tr.x, tr.y, tr.w, tr.h);
            } else {
                g.setColor(new Color(70, 40, 40, 120));
                g.fillRect(tr.x, tr.y, tr.w, tr.h);
            }
            g.setColor(new Color(30, 20, 20));
            g.drawRect(tr.x, tr.y, tr.w, tr.h);
        }

        // rocks
        for (Rock r : level.rocks) {
            g.setColor(new Color(90, 85, 80));
            g.fillRoundRect(r.x, r.y, r.w, r.h, 10, 10);
            g.setColor(new Color(50, 46, 42));
            g.drawRoundRect(r.x, r.y, r.w, r.h, 10, 10);
        }

        // hazards (spikes)
        for (Hazard hz : level.hazards) {
            g.setColor(new Color(200, 60, 50));
            int step = hz.w / 3;
            for (int i = 0; i < 3; i++) {
                int[] xs = { hz.x + i * step, hz.x + i * step + step / 2, hz.x + i * step + step };
                int[] ys = { hz.y + hz.h, hz.y, hz.y + hz.h };
                g.fillPolygon(xs, ys, 3);
            }
        }

        // sentry drones
        for (Drone d : level.drones) {
            int dx = (int) d.x, dy = (int) d.y;
            g.setColor(new Color(40, 40, 45));
            g.fillRoundRect(dx, dy, d.w, d.h, 8, 8);
            g.setColor(d.chasing ? new Color(255, 70, 60) : new Color(255, 190, 60));
            g.fillOval(dx + d.w / 2 - 5, dy + d.h / 2 - 5, 10, 10); // eye
            g.setColor(new Color(20, 20, 22));
            g.fillRect(dx - 3, dy + d.h - 5, d.w + 6, 5); // tread
            if (d.chasing) {
                g.setColor(new Color(255, 80, 60));
                g.drawOval(dx - 6, dy - 10, d.w + 12, d.h + 16);
            }
        }

        // turrets (barrel aimed toward the player)
        for (Turret tu : level.turrets) {
            double angle = Math.atan2(player.y + player.h / 2.0 - tu.y, player.x + player.w / 2.0 - tu.x);
            g.setColor(new Color(70, 60, 65));
            g.fillOval(tu.x - 18, tu.y - 18, 36, 36);
            g.setColor(new Color(200, 90, 70));
            int bx = tu.x + (int) (Math.cos(angle) * 24);
            int by = tu.y + (int) (Math.sin(angle) * 24);
            g.setStroke(new BasicStroke(5));
            g.drawLine(tu.x, tu.y, bx, by);
            g.setStroke(new BasicStroke(1));
            double chargeFrac = 1.0 - Math.max(0, tu.cooldown) / (double) tu.fireInterval;
            g.setColor(new Color(255, 210, 120));
            g.fillArc(tu.x - 12, tu.y - 12, 24, 24, 90, -(int) (360 * chargeFrac));
        }

        // projectiles
        for (Projectile p : level.projectiles) {
            g.setColor(new Color(255, 150, 60, 110));
            g.fillOval((int) p.x - p.r - 3, (int) p.y - p.r - 3, (p.r + 3) * 2, (p.r + 3) * 2);
            g.setColor(new Color(255, 200, 90));
            g.fillOval((int) p.x - p.r, (int) p.y - p.r, p.r * 2, p.r * 2);
        }

        // signals
        double pulse = 3 * Math.sin(frameCount * 0.12);
        for (Signal s : level.signals) {
            if (s.collected) continue;
            int r = (int) (9 + pulse);
            g.setColor(new Color(255, 220, 90, 90));
            g.fillOval(s.x - r - 4, s.y - r - 4, (r + 4) * 2, (r + 4) * 2);
            g.setColor(new Color(255, 220, 90));
            g.fillOval(s.x - r, s.y - r, r * 2, r * 2);
            g.setColor(new Color(255, 250, 200));
            g.fillOval(s.x - 3, s.y - 3, 6, 6);
        }

        // tower
        Tower t = level.tower;
        Color towerColor = t.repaired ? new Color(180, 200, 220) : new Color(120, 80, 60);
        g.setColor(towerColor);
        g.fillRect(t.x, t.y, t.w, t.h);
        g.setColor(t.repaired ? new Color(140, 160, 190) : new Color(80, 50, 40));
        g.fillOval(t.x - 10, t.y - 14, t.w + 20, 24);

        if (t.repaired) {
            g.setColor(new Color(120, 220, 255, 140));
            for (int i = 1; i <= 3; i++) {
                int radius = 20 + i * 14 + (int) (6 * Math.sin(frameCount * 0.05 + i));
                g.drawArc(t.centerX() - radius, t.y - 20 - radius / 2, radius * 2, radius, 200, 140);
            }
        } else {
            // repair progress ring
            g.setColor(Color.DARK_GRAY);
            g.drawOval(t.centerX() - 34, t.centerY() - 34, 68, 68);
            g.setColor(new Color(90, 220, 140));
            g.fillArc(t.centerX() - 34, t.centerY() - 34, 68, 68, 90, -(int) (360 * (t.progress / 100.0)));
            g.setColor(Color.WHITE);
            g.drawString((int) t.progress + "%", t.centerX() - 14, t.centerY() + 5);
        }

        // open gate glow once repaired
        if (t.repaired) {
            g.setColor(new Color(255, 255, 255, 40));
            g.fillRect(WIDTH - 6, HUD_HEIGHT, 6, HEIGHT - HUD_HEIGHT);
        }
    }

    private void drawPlayer(Graphics2D g) {
        int px = (int) player.x;
        int py = (int) player.y + (int) (Math.sin(player.bob * 0.3) * 2);

        boolean flicker = player.invulnerable > 0 && (player.invulnerable / 6) % 2 == 0;
        Color body = flicker ? new Color(255, 150, 150) : new Color(180, 200, 210);

        g.setColor(Color.BLACK);
        g.fillOval(px + 2, py + player.h - 4, player.w - 4, 8); // shadow

        g.setColor(body);
        g.fillRoundRect(px, py + 8, player.w, player.h - 8, 6, 6);
        g.setColor(new Color(90, 110, 120));
        g.fillOval(px + 4, py, player.w - 8, 16); // head
        g.setColor(new Color(120, 220, 255));
        g.fillOval(px + 8, py + 4, 6, 6); // eye
        g.setColor(new Color(200, 60, 60));
        g.drawLine(px + player.w / 2, py, px + player.w / 2, py - 8);
        g.fillOval(px + player.w / 2 - 2, py - 11, 4, 4); // antenna tip
    }

    private void drawHud(Graphics2D g) {
        g.setColor(new Color(0, 0, 0, 160));
        g.fillRect(0, 0, WIDTH, HUD_HEIGHT);

        // energy bar
        g.setColor(Color.WHITE);
        g.drawString("ENERGY", 12, 18);
        g.setColor(Color.DARK_GRAY);
        g.fillRect(12, 24, 160, 14);
        Color ebarColor = player.energy > 50 ? new Color(80, 200, 100)
                : player.energy > 20 ? new Color(220, 190, 60) : new Color(210, 60, 60);
        g.setColor(ebarColor);
        g.fillRect(12, 24, (int) (1.6 * player.energy), 14);
        g.setColor(Color.WHITE);
        g.drawRect(12, 24, 160, 14);

        g.drawString("Signals: " + player.signalsCollected + " / " + level.tower.required, 190, 18);
        g.drawString("Region: " + level.name + "  (" + (currentLevelIndex + 1) + "/" + levels.size() + ")", 190, 36);

        g.drawString("Move: WASD/Arrows   Repair: hold E near tower   Restart: R", WIDTH - 430, 18);
    }

    private void drawMessage(Graphics2D g) {
        g.setFont(g.getFont().deriveFont(Font.BOLD, 16f));
        FontMetrics fm = g.getFontMetrics();
        int textW = fm.stringWidth(message);
        int boxX = WIDTH / 2 - textW / 2 - 16;
        int boxY = HEIGHT - 60;
        g.setColor(new Color(0, 0, 0, 170));
        g.fillRoundRect(boxX, boxY, textW + 32, 34, 12, 12);
        g.setColor(Color.WHITE);
        g.drawString(message, WIDTH / 2 - textW / 2, boxY + 22);
        g.setFont(g.getFont().deriveFont(Font.PLAIN, 12f));
    }

    private void drawFade(Graphics2D g) {
        int alpha = (int) (255 * (1 - transitionTimer / 60.0));
        g.setColor(new Color(0, 0, 0, Math.min(255, alpha)));
        g.fillRect(0, 0, WIDTH, HEIGHT);
    }

    private void drawCenteredScreen(Graphics2D g, String title, Color titleColor, String line1, String line2) {
        g.setColor(new Color(10, 10, 15));
        g.fillRect(0, 0, WIDTH, HEIGHT);
        g.setColor(titleColor);
        g.setFont(g.getFont().deriveFont(Font.BOLD, 42f));
        FontMetrics fm = g.getFontMetrics();
        g.drawString(title, WIDTH / 2 - fm.stringWidth(title) / 2, HEIGHT / 2 - 40);

        g.setFont(g.getFont().deriveFont(Font.PLAIN, 16f));
        fm = g.getFontMetrics();
        g.setColor(Color.LIGHT_GRAY);
        g.drawString(line1, WIDTH / 2 - fm.stringWidth(line1) / 2, HEIGHT / 2);
        g.drawString(line2, WIDTH / 2 - fm.stringWidth(line2) / 2, HEIGHT / 2 + 30);
    }

    // ---------------------------------------------------------------
    // Input
    // ---------------------------------------------------------------

    @Override
    public void keyPressed(KeyEvent e) {
        int code = e.getKeyCode();
        if (code >= 0 && code < keys.length) keys[code] = true;
        if (code == KeyEvent.VK_ESCAPE) System.exit(0);
    }

    @Override
    public void keyReleased(KeyEvent e) {
        int code = e.getKeyCode();
        if (code >= 0 && code < keys.length) keys[code] = false;
    }

    @Override
    public void keyTyped(KeyEvent e) {
        // unused
    }

    // ---------------------------------------------------------------
    // Entry point
    // ---------------------------------------------------------------

    public static void main(String[] args) {
        Frame frame = new Frame("The Last Signal");
        LastSignal game = new LastSignal();
        frame.add(game);
        frame.pack();
        frame.setResizable(false);
        frame.setLocationRelativeTo(null);
        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                System.exit(0);
            }
        });
        frame.setVisible(true);
        game.start();
    }
} 
