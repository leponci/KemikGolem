package me.kemikgolem;

import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.entity.Display;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.IronGolem;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * Tek bir Kemik Golemi savaşı: doğuş animasyonu, hareket, 5 komboluk saldırı,
 * kristal dalgaları (yalnızca okla patlatılır), can barı ve ölüm sekansı.
 */
final class GolemBoss {

    private enum State { SPAWNING, ACTIVE, DYING, DEAD }

    // ---- doğuş zaman çizelgesi (tick)
    private static final int SKULL_COUNT = 48;
    private static final int CONV_START = 60;
    private static final int CONV_END = 110;
    private static final int CLIMAX = 112;
    private static final int LANDING = 150;
    private static final int ROAR_END = 192;
    private static final int SPAWN_END = 205;

    private final KemikGolemPlugin plugin;
    private final World world;
    private final Location origin;
    private final Random rnd = new Random();

    // config
    private final double maxHp;
    private final double baseDmg;
    private final double baseSpeed;
    private final double hitboxScale;
    private final double detect;
    private final double enrageThr;
    private final double barRange;
    private final int crystalsPerWave;
    private final int crystalsEnraged;
    private final int crystalLife;
    private final int waveCooldown;
    private final double crystalDmg;
    private final double healPct;
    private final double minR;
    private final double maxR;

    // durum
    private State state = State.SPAWNING;
    private boolean cleaned;
    private int age;          // her tick artar
    private int activeT;
    private int dyingT;
    private double hp;
    private boolean enraged;
    private float yaw;
    private final Location pos;
    private Player target;
    private BukkitTask task;

    private final List<SwarmSkull> swarm = new ArrayList<>();
    private GolemModel model;
    private IronGolem hitbox;
    private BossBar bar;

    // savaş
    private List<Step> steps;
    private int stepIdx;
    private int stepTick;
    private int attackCd = 40;
    private int lastCombo = -1;
    private int staggerTicks;
    private float walkPhase;
    private float lastSign;
    private Location leapFrom;
    private Location leapTo;

    // kristaller
    private final Map<UUID, Crystal> crystals = new LinkedHashMap<>();
    private int pendingCrystals;
    private int waveNo;
    private int waveCd = 100;
    private final Set<UUID> participants = new HashSet<>();

    GolemBoss(KemikGolemPlugin plugin, Location loc) {
        this.plugin = plugin;
        this.world = loc.getWorld();
        var cfg = plugin.getConfig();
        maxHp = cfg.getDouble("boss.max-health", 1500.0);
        baseDmg = cfg.getDouble("boss.base-damage", 8.0);
        baseSpeed = cfg.getDouble("boss.move-speed", 0.17);
        hitboxScale = cfg.getDouble("boss.hitbox-scale", 2.8);
        detect = cfg.getDouble("boss.detect-range", 60.0);
        enrageThr = cfg.getDouble("boss.enrage-below", 0.5);
        barRange = cfg.getDouble("boss.bar-range", 90.0);
        crystalsPerWave = cfg.getInt("crystals.per-wave", 4);
        crystalsEnraged = cfg.getInt("crystals.per-wave-enraged", 6);
        crystalLife = cfg.getInt("crystals.lifetime-ticks", 300);
        waveCooldown = cfg.getInt("crystals.wave-cooldown-ticks", 220);
        crystalDmg = cfg.getDouble("crystals.damage", 90.0);
        healPct = cfg.getDouble("crystals.heal-percent-if-expired", 2.0);
        minR = cfg.getDouble("crystals.min-radius", 9.0);
        maxR = cfg.getDouble("crystals.max-radius", 15.0);
        hp = maxHp;

        double gy = groundY(loc.getX(), loc.getY(), loc.getZ());
        this.origin = new Location(world, loc.getX(), gy, loc.getZ());
        this.pos = origin.clone();
    }

    // ================================================================== yaşam döngüsü

    void start() {
        task = new BukkitRunnable() {
            @Override
            public void run() {
                try {
                    tick();
                } catch (Throwable ex) {
                    plugin.getLogger().log(Level.SEVERE, "Kemik Golemi hata verdi, kaldırılıyor", ex);
                    cleanup();
                }
            }
        }.runTaskTimer(plugin, 1L, 1L);
    }

    boolean isDead() {
        return state == State.DEAD;
    }

    boolean isHitbox(Entity e) {
        return hitbox != null && e != null && e.getUniqueId().equals(hitbox.getUniqueId());
    }

    boolean isCrystal(Entity e) {
        return e != null && crystals.containsKey(e.getUniqueId());
    }

    String describe() {
        return "durum=" + state + " can=" + (int) hp + "/" + (int) maxHp + " ofkeli=" + enraged
                + " kristal=" + crystals.size() + " dalga=" + waveNo
                + " konum=" + pos.getBlockX() + "," + pos.getBlockY() + "," + pos.getBlockZ();
    }

    void setHealth(double v) {
        hp = Math.max(1, Math.min(maxHp, v));
        updateBar();
    }

    void forceWave() {
        if (state == State.ACTIVE && !waveActive()) {
            startWave();
        }
    }

    void cleanup() {
        if (cleaned) {
            return;
        }
        cleaned = true;
        state = State.DEAD;
        if (task != null) {
            task.cancel();
        }
        for (SwarmSkull s : swarm) {
            s.remove();
        }
        swarm.clear();
        if (model != null) {
            model.remove();
        }
        if (hitbox != null && hitbox.isValid()) {
            hitbox.remove();
        }
        for (Crystal c : crystals.values()) {
            if (c.e.isValid()) {
                c.e.remove();
            }
        }
        crystals.clear();
        if (bar != null) {
            bar.removeAll();
        }
        plugin.unregister(this);
    }

    private void tick() {
        age++;
        switch (state) {
            case SPAWNING:
                tickSpawn();
                break;
            case ACTIVE:
                tickActive();
                break;
            case DYING:
                tickDying();
                break;
            default:
                break;
        }
        if (bar != null && age % 20 == 0) {
            updateBarPlayers();
        }
    }

    // ================================================================== DOĞUŞ

    private final class SwarmSkull {
        final ItemDisplay d;
        final double a0 = rnd.nextDouble() * Math.PI * 2;
        final double r0 = 7 + rnd.nextDouble() * 9;
        final double h0 = 7 + rnd.nextDouble() * 10;
        final double sx = (rnd.nextDouble() - 0.5) * 3.2;
        final double sy = 0.6 + rnd.nextDouble() * 6.6;
        final double sz = (rnd.nextDouble() - 0.5) * 1.4;
        final boolean wither = rnd.nextInt(4) == 0;
        int born;

        SwarmSkull(int t) {
            born = t;
            d = world.spawn(at(t), ItemDisplay.class);
            d.setItemStack(new ItemStack(wither ? Material.WITHER_SKELETON_SKULL : Material.SKELETON_SKULL));
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.HEAD);
            d.setPersistent(false);
            d.setViewRange(3f);
            d.setBillboard(Display.Billboard.FIXED);
            GolemModel.smooth(d);
            world.spawnParticle(Particle.SOUL, d.getLocation(), 8, 0.3, 0.3, 0.3, 0.03);
        }

        Location at(int tt) {
            double u = Math.max(0, Math.min(1, (tt - CONV_START) / (double) (CONV_END - CONV_START)));
            double e = u * u * (3 - 2 * u);
            double ang = a0 + tt * 0.035 + e * Math.PI * 5;
            double rad = r0 * (1 - e);
            double hy = h0 * (1 - e) + sy * e + Math.sin(tt * 0.1 + a0) * 0.5 * (1 - e);
            return new Location(world,
                    origin.getX() + Math.cos(ang) * rad + sx * e,
                    origin.getY() + hy,
                    origin.getZ() + Math.sin(ang) * rad + sz * e);
        }

        void update(int tt) {
            Location l = at(tt);
            d.teleport(l);
            if (tt % 3 == 0) {
                float grow = Math.min(1f, (tt - born) / 12f);
                float size = (wither ? 2.6f : 2.2f) * grow * plugin.skullScale();
                float spin = tt * 0.22f + (float) a0;
                d.setInterpolationDelay(0);
                d.setInterpolationDuration(3);
                d.setTransformation(new Transformation(new Vector3f(),
                        new Quaternionf().rotateY(spin).rotateX(spin * 0.6f),
                        new Vector3f(size), new Quaternionf()));
            }
            if (rnd.nextInt(5) == 0) {
                world.spawnParticle(Particle.SOUL_FIRE_FLAME, l, 1, 0.05, 0.05, 0.05, 0.01);
            }
        }

        void remove() {
            if (d.isValid()) {
                d.remove();
            }
        }
    }

    private void tickSpawn() {
        int t = age;
        Location core = origin.clone().add(0, 5, 0);

        if (t == 1) {
            sound(origin, Sound.ENTITY_WITHER_SPAWN, 3f, 0.5f);
            world.strikeLightningEffect(origin.clone().add(5, 0, 5));
            titleNear("§5§l☠ KEMİK GOLEMİ ☠", "§7Gökyüzü kafataslarıyla doluyor...", 10, 60, 20);
        }

        if (t <= 24) {
            for (int i = 0; i < 2 && swarm.size() < SKULL_COUNT; i++) {
                swarm.add(new SwarmSkull(t));
            }
        }

        if (t <= CONV_END) {
            for (SwarmSkull s : swarm) {
                s.update(t);
            }
            // yere pulsing ruh halkası (yaklaştıkça daralır)
            if (t % 2 == 0) {
                double u = Math.max(0, Math.min(1, (t - CONV_START) / (double) (CONV_END - CONV_START)));
                double ringR = 11 * (1 - u) + 1.5;
                for (int i = 0; i < 24; i++) {
                    double a = i * Math.PI * 2 / 24 + t * 0.05;
                    world.spawnParticle(Particle.SOUL_FIRE_FLAME,
                            origin.getX() + Math.cos(a) * ringR, origin.getY() + 0.15,
                            origin.getZ() + Math.sin(a) * ringR, 1, 0, 0, 0, 0);
                }
            }
            if (t % 14 == 0) {
                float pitch = 0.5f + 1.4f * Math.min(1f, t / (float) CONV_END);
                sound(core, Sound.ENTITY_WITHER_AMBIENT, 2.5f, pitch);
            }
            if (t >= CONV_START && t % 4 == 0) {
                world.spawnParticle(Particle.REVERSE_PORTAL, core, 20, 2.0, 2.5, 2.0, 0.4);
                world.spawnParticle(Particle.ELECTRIC_SPARK, core, 6, 1.5, 2.0, 1.5, 0.3);
            }
            if (t == 85) {
                world.strikeLightningEffect(origin.clone().add(-6, 0, 3));
            }
        }

        if (t == CLIMAX) {
            climax(core);
        }
        if (t == CLIMAX + 2 && model != null) {
            // parçalar yerine uçar
            model.pose(Pose.neutral(), 0f);
            model.flush(yaw, 36);
        }
        if (t > CLIMAX && t <= CLIMAX + 60 && bar != null) {
            bar.setProgress(Math.min(1.0, (t - CLIMAX) / 60.0));
        }
        if (t > CLIMAX && t < LANDING && t % 3 == 0) {
            world.spawnParticle(Particle.END_ROD, origin.clone().add(0, 4, 0), 14, 3.5, 3.5, 3.5, 0.25);
            world.spawnParticle(Particle.CLOUD, origin.clone().add(0, 0.5, 0), 6, 2.5, 0.2, 2.5, 0.05);
        }
        if (t == LANDING) {
            sound(origin, Sound.ENTITY_IRON_GOLEM_DEATH, 4f, 0.4f);
            sound(origin, Sound.BLOCK_ANVIL_LAND, 3f, 0.4f);
            sound(origin, Sound.ENTITY_GENERIC_EXPLODE, 3f, 0.6f);
            world.spawnParticle(Particle.EXPLOSION_EMITTER, origin.clone().add(0, 1, 0), 2, 1, 0.2, 1, 0);
            shockwave(origin.clone(), 12, 0, 1.2, 0.55);
            Pose roar = Pose.neutral();
            roar.arms(70f, 75f, 0f);
            roar.torsoPitch = -18f;
            roar.headPitch = -32f;
            roar.core = 1.8f;
            roar.bodyY = 0.2f;
            model.pose(roar, 0f);
            model.flush(yaw, 12);
            titleNear("§c§lUYANDI!", "§7Kristalleri oklarla parçala!", 5, 50, 20);
        }
        if (t > LANDING && t < ROAR_END && t % 10 == 0) {
            sound(origin, Sound.ENTITY_ENDER_DRAGON_GROWL, 4f, 0.55f);
            ringParticles(origin.clone().add(0, 0.3, 0), 6 + (t - LANDING) * 0.18, Particle.CLOUD, 36);
        }
        if (t == ROAR_END) {
            model.pose(Pose.neutral(), 0f);
            model.flush(yaw, 14);
        }
        if (t > LANDING && t % 2 == 0 && model != null) {
            model.orbitTick(yaw, age * 0.09f, 2);
        }
        if (t >= SPAWN_END) {
            state = State.ACTIVE;
            activeT = 0;
            waveCd = 100;
            attackCd = 40;
        }
    }

    private void climax(Location core) {
        sound(origin, Sound.ENTITY_WITHER_SPAWN, 5f, 0.7f);
        sound(origin, Sound.ENTITY_GENERIC_EXPLODE, 5f, 0.5f);
        sound(origin, Sound.ENTITY_LIGHTNING_BOLT_THUNDER, 5f, 0.6f);
        world.spawnParticle(Particle.EXPLOSION_EMITTER, core, 4, 2, 2, 2, 0);
        world.spawnParticle(Particle.SONIC_BOOM, core, 1, 0, 0, 0, 0);
        world.spawnParticle(Particle.TOTEM_OF_UNDYING, core, 120, 2.5, 3, 2.5, 0.4);
        world.spawnParticle(Particle.SCULK_SOUL, core, 60, 2.5, 3, 2.5, 0.1);
        world.strikeLightningEffect(origin.clone().add(4, 0, -4));
        world.strikeLightningEffect(origin.clone().add(-4, 0, -4));
        world.strikeLightningEffect(origin);
        for (SwarmSkull s : swarm) {
            world.spawnParticle(Particle.POOF, s.d.getLocation(), 4, 0.2, 0.2, 0.2, 0.02);
            s.remove();
        }
        swarm.clear();

        // gerçek hitbox: görünmez, AI'sız demir golem
        hitbox = world.spawn(pos, IronGolem.class);
        hitbox.setInvisible(true);
        hitbox.setAI(false);
        hitbox.setSilent(true);
        hitbox.setPersistent(false);
        hitbox.setRemoveWhenFarAway(false);
        hitbox.setPlayerCreated(false);
        AttributeInstance sc = hitbox.getAttribute(Attribute.SCALE);
        if (sc != null) {
            sc.setBaseValue(hitboxScale);
        }

        model = new GolemModel(pos, plugin.skullScale(), plugin.flipFront());
        model.scatter(rnd, yaw);

        bar = Bukkit.createBossBar(barTitle(), BarColor.PURPLE, BarStyle.SEGMENTED_20);
        bar.setProgress(0.0);
        updateBarPlayers();

        for (Player p : world.getPlayers()) {
            double d = p.getLocation().distance(origin);
            if (d < 20) {
                Vector away = p.getLocation().toVector().subtract(origin.toVector()).setY(0);
                if (away.lengthSquared() < 0.01) {
                    away = new Vector(1, 0, 0);
                }
                p.setVelocity(away.normalize().multiply(1.1).setY(0.45));
            }
        }
    }

    // ================================================================== AKTİF SAVAŞ

    private void tickActive() {
        activeT++;
        if (hitbox == null || !hitbox.isValid()) {
            plugin.getLogger().warning("Kemik Golemi hitbox'ı kayboldu, boss kaldırılıyor.");
            cleanup();
            return;
        }
        if (activeT % 10 == 1) {
            pickTarget();
        }
        tickCrystals();
        if (activeT % 20 == 0) {
            updateBar();
        }
        if (staggerTicks > 0) {
            tickStagger();
        } else if (steps != null) {
            runStep();
        } else {
            locomotion();
        }
        if (age % 2 == 0) {
            model.orbitTick(yaw, age * 0.09f, 2);
        }
        ambient();
        if (!waveActive()) {
            if (waveCd > 0) {
                waveCd--;
            } else if (state == State.ACTIVE) {
                startWave();
            }
        }
    }

    private void ambient() {
        if (age % 2 == 0) {
            world.spawnParticle(Particle.SOUL_FIRE_FLAME, model.eyeWorld(pos, yaw, 1), 1, 0.02, 0.02, 0.02, 0);
            world.spawnParticle(Particle.SOUL_FIRE_FLAME, model.eyeWorld(pos, yaw, -1), 1, 0.02, 0.02, 0.02, 0);
        }
        if (age % 5 == 0) {
            world.spawnParticle(Particle.SOUL, pos.getX(), pos.getY() + 0.3, pos.getZ(), 2, 1.8, 0.1, 1.8, 0.01);
        }
        if (age % 60 == 0) {
            sound(pos, Sound.ENTITY_WITHER_AMBIENT, 1.5f, 0.5f);
        }
    }

    private void pickTarget() {
        Player best = null;
        double bd = detect;
        for (Player p : victims()) {
            double d = p.getLocation().distance(pos);
            if (d < bd) {
                bd = d;
                best = p;
            }
        }
        target = best;
    }

    private List<Player> victims() {
        List<Player> list = new ArrayList<>();
        for (Player p : world.getPlayers()) {
            if (p.isDead()) {
                continue;
            }
            GameMode gm = p.getGameMode();
            if (gm == GameMode.SURVIVAL || gm == GameMode.ADVENTURE) {
                list.add(p);
            }
        }
        return list;
    }

    private double speed() {
        return baseSpeed * (enraged ? 1.35 : 1.0);
    }

    private void locomotion() {
        if (attackCd > 0) {
            attackCd--;
        }
        if (target == null || !target.isValid() || target.isDead()) {
            idlePose();
            return;
        }
        Vector d = target.getLocation().toVector().subtract(pos.toVector());
        d.setY(0);
        double dist = d.length();
        yaw = approachYaw(yaw, yawOf(d), 7f);

        if (attackCd <= 0 && tryStartCombo(dist)) {
            return;
        }
        if (dist > 4.3) {
            Vector n = d.clone().normalize().multiply(speed());
            stepMove(n.getX(), n.getZ());
            if (age % 2 == 0) {
                walkPhase += 0.5f;
                float s = (float) Math.sin(walkPhase);
                Pose p = Pose.neutral();
                p.lLeg = s * 32f;
                p.rLeg = -s * 32f;
                p.lSP = -s * 26f;
                p.rSP = s * 26f;
                p.bodyY = -Math.abs((float) Math.cos(walkPhase)) * 0.22f;
                p.torsoYaw = s * 6f;
                p.torsoRoll = s * 2.5f;
                p.torsoPitch = 6f;
                p.core = 1f + 0.15f * (float) Math.sin(age * 0.2);
                model.pose(p, age);
                model.flush(yaw, 2);
                float sign = Math.signum(s);
                if (sign != 0 && sign != lastSign) {
                    lastSign = sign;
                    footstep();
                }
            }
        } else {
            idlePose();
        }
    }

    private void idlePose() {
        if (age % 4 == 0) {
            Pose p = Pose.neutral();
            p.bodyY = (float) Math.sin(age * 0.08) * 0.08f;
            p.core = 1f + 0.2f * (float) Math.sin(age * 0.15);
            p.headYaw = (float) Math.sin(age * 0.03) * 12f;
            model.pose(p, age);
            model.flush(yaw, 4);
        }
    }

    private void footstep() {
        sound(pos, Sound.ENTITY_IRON_GOLEM_STEP, 3f, 0.45f);
        BlockData bd = floorData(pos);
        world.spawnParticle(Particle.BLOCK, pos.getX(), pos.getY() + 0.1, pos.getZ(), 14, 1.2, 0.05, 1.2, 0.1, bd);
    }

    private BlockData floorData(Location l) {
        Block b = world.getBlockAt(l.getBlockX(), (int) Math.floor(l.getY()) - 1, l.getBlockZ());
        BlockData bd = b.getBlockData();
        if (bd.getMaterial().isAir()) {
            bd = Material.STONE.createBlockData();
        }
        return bd;
    }

    // ------------------------------------------------------------------ hareket

    private double groundY(double x, double y, double z) {
        int bx = (int) Math.floor(x);
        int bz = (int) Math.floor(z);
        int startY = (int) Math.floor(y) + 4;
        int minY = Math.max(world.getMinHeight(), startY - 28);
        for (int by = startY; by > minY; by--) {
            Block b = world.getBlockAt(bx, by, bz);
            if (!b.isPassable()) {
                return by + 1.0;
            }
        }
        return y;
    }

    private void stepMove(double dx, double dz) {
        double nx = pos.getX() + dx;
        double nz = pos.getZ() + dz;
        double gy = groundY(nx, pos.getY(), nz);
        if (gy - pos.getY() > 2.2) {
            return;
        }
        double ny = pos.getY();
        if (gy > ny) {
            ny = Math.min(gy, ny + 0.5);
        } else if (gy < ny) {
            ny = Math.max(gy, ny - 0.6);
        }
        pos.setX(nx);
        pos.setY(ny);
        pos.setZ(nz);
        syncPos();
    }

    private void syncPos() {
        Location l = pos.clone();
        l.setYaw(yaw);
        hitbox.teleport(l);
        model.teleport(pos);
    }

    private Vector forward() {
        double r = Math.toRadians(yaw);
        return new Vector(-Math.sin(r), 0, Math.cos(r));
    }

    private static float yawOf(Vector d) {
        return (float) Math.toDegrees(Math.atan2(-d.getX(), d.getZ()));
    }

    private static float approachYaw(float cur, float want, float max) {
        float diff = want - cur;
        while (diff > 180f) {
            diff -= 360f;
        }
        while (diff < -180f) {
            diff += 360f;
        }
        if (diff > max) {
            diff = max;
        } else if (diff < -max) {
            diff = -max;
        }
        return cur + diff;
    }

    // ================================================================== KOMBOLAR

    private static final class Step {
        final int dur;
        final Pose pose;
        Runnable start;
        Runnable end;
        Consumer<Integer> hook;
        double lunge;
        boolean aim;
        float yawAdd;

        Step(int dur, Pose pose) {
            this.dur = dur;
            this.pose = pose;
        }

        Step onStart(Runnable r) {
            this.start = r;
            return this;
        }

        Step onEnd(Runnable r) {
            this.end = r;
            return this;
        }

        Step hook(Consumer<Integer> c) {
            this.hook = c;
            return this;
        }

        Step lunge(double l) {
            this.lunge = l;
            return this;
        }

        Step aim() {
            this.aim = true;
            return this;
        }

        Step spin(float deg) {
            this.yawAdd = deg;
            return this;
        }
    }

    private boolean tryStartCombo(double dist) {
        int c;
        if (dist > 10 && dist < 28) {
            if (rnd.nextInt(25) != 0) {
                return false;
            }
            c = 3;
        } else if (dist <= 7.2) {
            int[] pool = {0, 1, 2, 4};
            do {
                c = pool[rnd.nextInt(pool.length)];
            } while (c == lastCombo);
        } else {
            return false;
        }
        lastCombo = c;
        steps = buildCombo(c);
        stepIdx = 0;
        stepTick = 0;
        return true;
    }

    /** Konsol/test için belirli bir komboyu zorla başlatır. */
    boolean forceCombo(int c) {
        if (state != State.ACTIVE || staggerTicks > 0 || steps != null || c < 0 || c > 4) {
            return false;
        }
        lastCombo = c;
        steps = buildCombo(c);
        stepIdx = 0;
        stepTick = 0;
        return true;
    }

    private List<Step> buildCombo(int c) {
        switch (c) {
            case 0:
                return comboDoubleFist();
            case 1:
                return comboGroundSlam();
            case 2:
                return comboWhirl();
            case 3:
                return comboLeap();
            default:
                return comboBarrage();
        }
    }

    private void runStep() {
        Step s = steps.get(stepIdx);
        if (stepTick == 0) {
            if (s.aim && target != null) {
                Vector d = target.getLocation().toVector().subtract(pos.toVector());
                d.setY(0);
                yaw = approachYaw(yaw, yawOf(d), 70f);
            }
            yaw += s.yawAdd;
            if (s.start != null) {
                s.start.run();
            }
            model.pose(s.pose, age);
            model.flush(yaw, s.dur);
        }
        if (s.hook != null) {
            s.hook.accept(stepTick);
        }
        if (s.lunge != 0) {
            Vector f = forward().multiply(s.lunge / s.dur);
            stepMove(f.getX(), f.getZ());
        }
        stepTick++;
        if (stepTick >= s.dur) {
            if (s.end != null) {
                s.end.run();
            }
            if (steps == null || state != State.ACTIVE) {
                return;
            }
            stepIdx++;
            stepTick = 0;
            if (stepIdx >= steps.size()) {
                steps = null;
                attackCd = (enraged ? 22 : 38) + rnd.nextInt(14);
            }
        }
    }

    private Pose base() {
        return Pose.neutral();
    }

    private Step wind(boolean right, int dur) {
        Pose p = base();
        p.torsoYaw = right ? -34f : 34f;
        p.torsoPitch = 12f;
        p.headYaw = right ? 18f : -18f;
        if (right) {
            p.rSP = -60f; p.rEl = 100f; p.rSR = 18f; p.lSP = 35f; p.lEl = 40f; p.lSR = 12f;
        } else {
            p.lSP = -60f; p.lEl = 100f; p.lSR = 18f; p.rSP = 35f; p.rEl = 40f; p.rSR = 12f;
        }
        return new Step(dur, p).aim().onStart(() -> sound(pos, Sound.ENTITY_ENDER_DRAGON_FLAP, 2f, 0.6f));
    }

    private Step punch(boolean right, int dur, double dmgMul, double reach, double lunge) {
        Pose p = base();
        p.torsoYaw = right ? 30f : -30f;
        p.torsoPitch = 30f;
        p.headPitch = 10f;
        if (right) {
            p.rSP = 72f; p.rEl = -6f; p.rSR = 3f; p.lSP = -35f; p.lEl = 40f;
        } else {
            p.lSP = 72f; p.lEl = -6f; p.lSR = 3f; p.rSP = -35f; p.rEl = 40f;
        }
        return new Step(dur, p).lunge(lunge).onEnd(() -> {
            hitCone(reach, 55, baseDmg * dmgMul, 1.4, 0.45);
            impactFx(3.8, 2.2);
        });
    }

    /** Kombo 1: Çifte Yumruk — sağ, sol, sonra çift el ezmesi. */
    private List<Step> comboDoubleFist() {
        List<Step> l = new ArrayList<>();
        l.add(wind(true, 9));
        l.add(punch(true, 5, 1.0, 6.5, 2.2));
        l.add(wind(false, 7));
        l.add(punch(false, 5, 1.0, 6.5, 2.2));

        Pose up = base().arms(165f, 15f, -10f);
        up.torsoPitch = -22f;
        up.headPitch = -12f;
        up.bodyY = 0.6f;
        up.core = 1.7f;
        l.add(new Step(13, up).aim().onStart(() -> sound(pos, Sound.ENTITY_ENDER_DRAGON_GROWL, 3f, 0.7f)));

        Pose down = base().arms(24f, 12f, 4f);
        down.torsoPitch = 52f;
        down.headPitch = 24f;
        down.bodyY = -0.9f;
        l.add(new Step(5, down).onEnd(() -> {
            Location c = pos.clone().add(forward().multiply(4.0));
            hitCone(7.0, 65, baseDmg * 1.3, 1.8, 0.7);
            slamFx(c);
            shockwave(c, 8, 0, 0.9, 0.0);
        }));
        l.add(new Step(16, down));
        return l;
    }

    /** Kombo 2: Yer Parçalayan — yükselir, yere vurur, genişleyen şok dalgası. */
    private List<Step> comboGroundSlam() {
        List<Step> l = new ArrayList<>();
        Pose up = base().arms(172f, 20f, -12f);
        up.torsoPitch = -25f;
        up.headPitch = -18f;
        up.bodyY = 0.9f;
        up.core = 2.0f;
        l.add(new Step(20, up).aim().onStart(() -> {
            sound(pos, Sound.ENTITY_ENDER_DRAGON_GROWL, 4f, 0.5f);
            ringParticles(pos.clone().add(0, 0.2, 0), 3.5, Particle.SOUL_FIRE_FLAME, 24);
        }).hook(i -> {
            if (i % 4 == 0) {
                world.spawnParticle(Particle.SOUL, pos.getX(), pos.getY() + 6, pos.getZ(), 6, 1.5, 0.5, 1.5, 0.05);
            }
        }));

        Pose down = base().arms(18f, 10f, 2f);
        down.torsoPitch = 55f;
        down.headPitch = 28f;
        down.bodyY = -1.1f;
        l.add(new Step(5, down).onEnd(() -> {
            Location c = pos.clone().add(forward().multiply(4.2));
            slamFx(c);
            sound(pos, Sound.ENTITY_GENERIC_EXPLODE, 4f, 0.5f);
            hitCone(6.5, 70, baseDmg * 1.3, 1.8, 0.7);
            shockwave(c, 12, baseDmg * 1.1, 1.1, 0.9);
        }));
        l.add(new Step(24, down));
        return l;
    }

    /** Kombo 3: Kasırga — kollar açık, 360° dönerek çevreyi ezer. */
    private List<Step> comboWhirl() {
        List<Step> l = new ArrayList<>();
        Pose t = base().arms(10f, 88f, 0f);
        t.torsoPitch = 12f;
        t.bodyY = -0.3f;
        t.core = 1.6f;
        l.add(new Step(10, t).aim().onStart(() -> sound(pos, Sound.ENTITY_WITHER_AMBIENT, 3f, 0.5f)));

        final Set<UUID> hit = new HashSet<>();
        for (int i = 0; i < 8; i++) {
            final int idx = i;
            Pose sp = base().arms(10f, 88f, 0f);
            sp.torsoPitch = 12f;
            sp.bodyY = -0.3f;
            sp.core = 1.6f;
            l.add(new Step(3, sp).spin(45f).lunge(1.0).hook(k -> {
                if (k == 0) {
                    ringParticles(pos.clone().add(0, 3.6, 0), 5.8, Particle.CLOUD, 30);
                    ringParticles(pos.clone().add(0, 2.2, 0), 5.0, Particle.CRIT, 24);
                    if (idx % 2 == 0) {
                        sound(pos, Sound.ENTITY_ENDER_DRAGON_FLAP, 3f, 0.5f);
                    }
                }
            }).onEnd(() -> {
                for (Player p : victims()) {
                    if (hit.contains(p.getUniqueId())) {
                        continue;
                    }
                    Vector d = p.getLocation().toVector().subtract(pos.toVector());
                    d.setY(0);
                    if (d.length() <= 7.6 && Math.abs(p.getLocation().getY() - pos.getY()) < 5) {
                        hit.add(p.getUniqueId());
                        hurt(p, baseDmg * 1.1, d, 1.7, 0.55);
                        world.spawnParticle(Particle.EXPLOSION, p.getLocation().add(0, 1, 0), 1);
                    }
                }
            }));
        }
        Pose dizzy = base();
        dizzy.headPitch = 28f;
        dizzy.torsoRoll = 8f;
        dizzy.torsoPitch = 18f;
        dizzy.bodyY = -0.2f;
        l.add(new Step(22, dizzy));
        return l;
    }

    /** Kombo 4: Atlayış Ezmesi — hedefin üstüne zıplar, inince şok dalgası. */
    private List<Step> comboLeap() {
        List<Step> l = new ArrayList<>();
        Pose crouch = base().arms(-45f, 14f, 30f);
        crouch.torsoPitch = 30f;
        crouch.bodyY = -0.9f;
        l.add(new Step(12, crouch).aim().onStart(() -> {
            sound(pos, Sound.ENTITY_IRON_GOLEM_HURT, 3f, 0.4f);
            world.spawnParticle(Particle.BLOCK, pos.getX(), pos.getY() + 0.2, pos.getZ(), 40, 1.5, 0.1, 1.5, 0.1,
                    floorData(pos));
        }));

        Pose air = base().arms(150f, 20f, -8f);
        air.torsoPitch = -10f;
        air.lLeg = 35f;
        air.rLeg = -15f;
        air.core = 1.8f;
        l.add(new Step(14, air).onStart(() -> {
            leapFrom = pos.clone();
            if (target != null) {
                Vector d = target.getLocation().toVector().subtract(pos.toVector());
                d.setY(0);
                double len = d.length();
                Vector n = len > 0.1 ? d.normalize() : forward();
                Location raw = target.getLocation().clone().subtract(n.multiply(1.5));
                leapTo = new Location(world, raw.getX(), groundY(raw.getX(), target.getLocation().getY(), raw.getZ()),
                        raw.getZ());
            } else {
                leapTo = pos.clone();
            }
            sound(pos, Sound.ENTITY_ENDER_DRAGON_FLAP, 4f, 0.5f);
            sound(pos, Sound.ENTITY_GENERIC_EXPLODE, 2f, 1.2f);
            world.spawnParticle(Particle.EXPLOSION, pos.clone().add(0, 0.3, 0), 3, 1, 0.1, 1, 0);
        }).hook(i -> leapMove(i + 1)));

        Pose dive = base().arms(55f, 12f, 4f);
        dive.torsoPitch = 38f;
        dive.headPitch = 18f;
        dive.legs(25f, 25f);
        l.add(new Step(12, dive).hook(i -> leapMove(15 + i)).onEnd(() -> {
            sound(pos, Sound.ENTITY_GENERIC_EXPLODE, 5f, 0.5f);
            sound(pos, Sound.ENTITY_IRON_GOLEM_DEATH, 4f, 0.4f);
            slamFx(pos.clone());
            for (Player p : victims()) {
                Vector d = p.getLocation().toVector().subtract(pos.toVector());
                d.setY(0);
                if (d.length() <= 6.0 && Math.abs(p.getLocation().getY() - pos.getY()) < 4) {
                    hurt(p, baseDmg * 1.5, d, 1.8, 0.9);
                }
            }
            shockwave(pos.clone(), 11, baseDmg * 0.9, 1.0, 0.8);
        }));

        Pose land = base().arms(25f, 14f, 6f);
        land.torsoPitch = 48f;
        land.headPitch = 22f;
        land.bodyY = -1.0f;
        l.add(new Step(26, land));
        return l;
    }

    private void leapMove(int tickIdx) {
        if (leapFrom == null || leapTo == null) {
            return;
        }
        double u = Math.min(1.0, tickIdx / 26.0);
        double x = leapFrom.getX() + (leapTo.getX() - leapFrom.getX()) * u;
        double z = leapFrom.getZ() + (leapTo.getZ() - leapFrom.getZ()) * u;
        double y = leapFrom.getY() + (leapTo.getY() - leapFrom.getY()) * u + 7.0 * 4.0 * u * (1 - u);
        pos.setX(x);
        pos.setY(y);
        pos.setZ(z);
        syncPos();
        if (tickIdx % 3 == 0) {
            world.spawnParticle(Particle.CLOUD, x, y + 0.5, z, 6, 1, 0.2, 1, 0.02);
        }
    }

    /** Kombo 5: Yumruk Yağmuru — 6 seri yumruk + devasa final. */
    private List<Step> comboBarrage() {
        List<Step> l = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            l.add(punch(i % 2 == 0, 4, 0.6, 6.5, 1.1).aim());
        }
        Pose back = base().arms(-70f, 14f, 80f);
        back.torsoPitch = -15f;
        back.bodyY = 0.2f;
        back.core = 1.8f;
        l.add(new Step(11, back).aim().onStart(() -> sound(pos, Sound.ENTITY_ENDER_DRAGON_GROWL, 3f, 0.9f)));

        Pose fin = base().arms(80f, 8f, -4f);
        fin.torsoPitch = 40f;
        fin.headPitch = 14f;
        fin.bodyY = -0.6f;
        l.add(new Step(5, fin).lunge(2.8).onEnd(() -> {
            hitCone(7.2, 70, baseDmg * 1.4, 2.2, 0.8);
            Location c = pos.clone().add(forward().multiply(4.2));
            slamFx(c);
            shockwave(c, 8, baseDmg * 0.8, 0.9, 0.7);
        }));

        Pose rec = base();
        rec.torsoPitch = 25f;
        rec.bodyY = -0.3f;
        rec.headPitch = 14f;
        l.add(new Step(20, rec));
        return l;
    }

    // ------------------------------------------------------------------ hasar & efektler

    private void hitCone(double range, double halfDeg, double dmg, double kb, double up) {
        Vector fwd = forward();
        for (Player p : victims()) {
            Vector d = p.getLocation().toVector().subtract(pos.toVector());
            d.setY(0);
            double dist = d.length();
            if (dist > range + 1.9) {
                continue;
            }
            if (Math.abs(p.getLocation().getY() - pos.getY()) > 5) {
                continue;
            }
            if (dist > 0.01) {
                double ang = Math.toDegrees(fwd.angle(d.clone().normalize()));
                if (ang > halfDeg) {
                    continue;
                }
            }
            hurt(p, dmg, d, kb, up);
        }
    }

    private void hurt(Player p, double dmg, Vector dir, double kb, double up) {
        if (dmg > 0 && hitbox != null) {
            p.damage(dmg, hitbox);
        }
        Vector v = dir.clone();
        v.setY(0);
        if (v.lengthSquared() < 1e-4) {
            v = forward();
        }
        v.normalize().multiply(kb);
        v.setY(up);
        p.setVelocity(v);
    }

    private void impactFx(double forwardDist, double height) {
        Location l = pos.clone().add(forward().multiply(forwardDist)).add(0, height, 0);
        world.spawnParticle(Particle.EXPLOSION, l, 2, 0.3, 0.3, 0.3, 0);
        world.spawnParticle(Particle.CRIT, l, 18, 0.6, 0.6, 0.6, 0.3);
        sound(l, Sound.ENTITY_IRON_GOLEM_ATTACK, 3f, 0.5f);
        sound(l, Sound.ENTITY_PLAYER_ATTACK_KNOCKBACK, 2f, 0.6f);
    }

    private void slamFx(Location c) {
        BlockData bd = floorData(c);
        world.spawnParticle(Particle.BLOCK, c.getX(), c.getY() + 0.3, c.getZ(), 90, 2.2, 0.3, 2.2, 0.25, bd);
        world.spawnParticle(Particle.EXPLOSION_EMITTER, c.getX(), c.getY() + 0.6, c.getZ(), 1, 0, 0, 0, 0);
        world.spawnParticle(Particle.LARGE_SMOKE, c.getX(), c.getY() + 0.5, c.getZ(), 25, 2, 0.3, 2, 0.05);
        sound(c, Sound.ENTITY_GENERIC_EXPLODE, 4f, 0.55f);
        sound(c, Sound.BLOCK_ANVIL_LAND, 3f, 0.35f);
    }

    private void ringParticles(Location c, double radius, Particle p, int n) {
        for (int i = 0; i < n; i++) {
            double a = i * Math.PI * 2 / n;
            world.spawnParticle(p, c.getX() + Math.cos(a) * radius, c.getY(), c.getZ() + Math.sin(a) * radius,
                    1, 0.05, 0.05, 0.05, 0.01);
        }
    }

    /** Genişleyen halka şeklinde şok dalgası; yerde duran oyunculara hasar verip havaya fırlatır. */
    private void shockwave(Location c, double maxRadius, double dmg, double kb, double launch) {
        final Location center = c.clone();
        final BlockData bd = floorData(center);
        new BukkitRunnable() {
            double r = 1.5;
            final Set<UUID> hit = new HashSet<>();

            @Override
            public void run() {
                if (state == State.DEAD || cleaned) {
                    cancel();
                    return;
                }
                r += 0.85;
                if (r > maxRadius) {
                    cancel();
                    return;
                }
                int n = (int) (r * 7) + 8;
                for (int i = 0; i < n; i++) {
                    double a = i * Math.PI * 2 / n;
                    double x = center.getX() + Math.cos(a) * r;
                    double z = center.getZ() + Math.sin(a) * r;
                    world.spawnParticle(Particle.BLOCK, x, center.getY() + 0.2, z, 2, 0.15, 0.25, 0.15, 0.05, bd);
                    if (i % 3 == 0) {
                        world.spawnParticle(Particle.CLOUD, x, center.getY() + 0.3, z, 1, 0.1, 0.1, 0.1, 0.01);
                    }
                }
                for (Player p : victims()) {
                    if (hit.contains(p.getUniqueId())) {
                        continue;
                    }
                    Vector d = p.getLocation().toVector().subtract(center.toVector());
                    d.setY(0);
                    double dist = d.length();
                    if (dist >= r - 1.3 && dist <= r + 0.5 && p.getLocation().getY() - center.getY() < 1.6) {
                        hit.add(p.getUniqueId());
                        hurt(p, dmg, d, kb, launch);
                    }
                }
            }
        }.runTaskTimer(plugin, 0L, 1L);
    }

    // ================================================================== KRİSTALLER

    private final class Crystal {
        final EnderCrystal e;
        int age;

        Crystal(EnderCrystal e) {
            this.e = e;
        }
    }

    private boolean waveActive() {
        return pendingCrystals > 0 || !crystals.isEmpty();
    }

    private Location chestBlock() {
        return pos.clone().add(0, 5, 0);
    }

    private void startWave() {
        waveNo++;
        int n = enraged ? crystalsEnraged : crystalsPerWave;
        titleNear("§d✦ §5§lRİTÜEL KRİSTALLERİ §d✦", "§7Okunu çek ve kristalleri patlat!", 5, 40, 15);
        sound(pos, Sound.ENTITY_ENDER_DRAGON_GROWL, 4f, 0.7f);
        sound(pos, Sound.BLOCK_END_PORTAL_SPAWN, 3f, 1.2f);
        double base = rnd.nextDouble() * Math.PI * 2;
        for (int i = 0; i < n; i++) {
            double ang = base + i * (Math.PI * 2 / n) + (rnd.nextDouble() - 0.5) * 0.5;
            double rad = minR + rnd.nextDouble() * Math.max(0.5, maxR - minR);
            double x = pos.getX() + Math.cos(ang) * rad;
            double z = pos.getZ() + Math.sin(ang) * rad;
            double y = groundY(x, pos.getY(), z);
            spawnCrystalAnim(new Location(world, x, y, z), i * 4);
        }
    }

    private void spawnCrystalAnim(final Location g, final int delay) {
        pendingCrystals++;
        new BukkitRunnable() {
            int k = 0;

            @Override
            public void run() {
                if (state != State.ACTIVE || cleaned) {
                    pendingCrystals = Math.max(0, pendingCrystals - 1);
                    cancel();
                    return;
                }
                k++;
                double prog = k / 30.0;
                if (k == 1) {
                    sound(g, Sound.ENTITY_EVOKER_PREPARE_SUMMON, 3f, 1.3f);
                }
                world.spawnParticle(Particle.END_ROD, g.getX(), g.getY() + 22 * (1 - prog), g.getZ(),
                        6, 0.12, 0.9, 0.12, 0.0);
                world.spawnParticle(Particle.ELECTRIC_SPARK, g.getX(), g.getY() + 22 * (1 - prog), g.getZ(),
                        4, 0.2, 1.2, 0.2, 0.2);
                double rr = 3.0 * (1 - prog) + 0.4;
                for (int i = 0; i < 8; i++) {
                    double a = i * Math.PI / 4 + k * 0.35;
                    world.spawnParticle(Particle.REVERSE_PORTAL, g.getX() + Math.cos(a) * rr, g.getY() + 0.2,
                            g.getZ() + Math.sin(a) * rr, 1, 0, 0.1, 0, 0.05);
                }
                if (k >= 30) {
                    EnderCrystal c = world.spawn(g.clone().add(0, 0.5, 0), EnderCrystal.class);
                    c.setShowingBottom(false);
                    c.setGlowing(true);
                    c.setPersistent(false);
                    c.setBeamTarget(chestBlock());
                    c.setCustomNameVisible(true);
                    c.setCustomName("§d✦ §5Kristal");
                    crystals.put(c.getUniqueId(), new Crystal(c));
                    pendingCrystals = Math.max(0, pendingCrystals - 1);
                    world.strikeLightningEffect(g);
                    world.spawnParticle(Particle.EXPLOSION, g.getX(), g.getY() + 1, g.getZ(), 2, 0.3, 0.3, 0.3, 0);
                    world.spawnParticle(Particle.TOTEM_OF_UNDYING, g.getX(), g.getY() + 1, g.getZ(), 40, 0.6, 1, 0.6, 0.3);
                    sound(g, Sound.BLOCK_AMETHYST_CLUSTER_BREAK, 3f, 0.6f);
                    cancel();
                }
            }
        }.runTaskTimer(plugin, Math.max(1, delay), 1L);
    }

    private void tickCrystals() {
        Iterator<Crystal> it = crystals.values().iterator();
        while (it.hasNext()) {
            Crystal c = it.next();
            c.age++;
            if (!c.e.isValid()) {
                it.remove();
                continue;
            }
            if (c.age % 10 == 0) {
                c.e.setBeamTarget(chestBlock());
                int sec = (crystalLife - c.age) / 20 + 1;
                c.e.setCustomName("§d✦ §5Kristal §8[§f" + sec + "s§8]");
            }
            if (c.age % 3 == 0) {
                Location l = c.e.getLocation().add(0, 1, 0);
                world.spawnParticle(Particle.END_ROD, l, 2, 0.4, 0.6, 0.4, 0.02);
            }
            if (c.age >= crystalLife) {
                Location l = c.e.getLocation().add(0, 1, 0);
                world.spawnParticle(Particle.EXPLOSION, l, 1);
                world.spawnParticle(Particle.SOUL, l, 25, 0.5, 0.5, 0.5, 0.1);
                sound(l, Sound.ENTITY_WITHER_BREAK_BLOCK, 2f, 0.8f);
                beamLine(l, chestBlock().add(0.5, 0.5, 0.5), Particle.SOUL_FIRE_FLAME);
                c.e.remove();
                it.remove();
                double heal = maxHp * healPct / 100.0;
                hp = Math.min(maxHp, hp + heal);
                floatText(model.headWorld(pos, yaw).add(0, 2.2, 0), "§a+" + (int) heal);
                updateBar();
                if (crystals.isEmpty() && pendingCrystals == 0) {
                    waveCd = waveCooldown;
                }
            }
        }
        if (crystals.isEmpty() && pendingCrystals == 0 && waveCd < 0) {
            waveCd = waveCooldown;
        }
    }

    /** Yalnızca okla vurulan kristal burada işlenir. */
    void crystalShot(Entity ent, Player shooter) {
        Crystal c = crystals.remove(ent.getUniqueId());
        if (c == null || state != State.ACTIVE) {
            return;
        }
        Location l = c.e.getLocation().add(0, 1, 0);
        c.e.remove();
        world.spawnParticle(Particle.EXPLOSION, l, 3, 0.4, 0.4, 0.4, 0);
        world.spawnParticle(Particle.END_ROD, l, 50, 0.6, 0.8, 0.6, 0.3);
        world.spawnParticle(Particle.SOUL, l, 25, 0.5, 0.6, 0.5, 0.1);
        sound(l, Sound.ENTITY_GENERIC_EXPLODE, 3f, 1.1f);
        sound(l, Sound.BLOCK_AMETHYST_CLUSTER_BREAK, 3f, 0.5f);
        beamLine(l, chestBlock().add(0.5, 0.5, 0.5), Particle.END_ROD);
        participants.add(shooter.getUniqueId());
        floatText(model.headWorld(pos, yaw).add(0, 2.2, 0), "§c-" + (int) crystalDmg);
        sound(pos, Sound.ENTITY_WITHER_HURT, 3f, 0.6f);
        actionBar(shooter, "§d✦ §fKristal patladı! §c-" + (int) crystalDmg + " §fgolem hasarı");

        damageBoss(crystalDmg);
        if (state == State.ACTIVE) {
            stagger();
            if (crystals.isEmpty() && pendingCrystals == 0) {
                waveCd = waveCooldown;
            }
        }
    }

    private void beamLine(Location from, Location to, Particle p) {
        Vector v = to.toVector().subtract(from.toVector());
        double len = v.length();
        if (len < 0.1) {
            return;
        }
        v.normalize();
        for (double d = 0; d < len; d += 0.6) {
            world.spawnParticle(p, from.getX() + v.getX() * d, from.getY() + v.getY() * d,
                    from.getZ() + v.getZ() * d, 1, 0, 0, 0, 0);
        }
    }

    private void floatText(Location l, String text) {
        final TextDisplay td = world.spawn(l, TextDisplay.class);
        td.setText(text);
        td.setBillboard(Display.Billboard.CENTER);
        td.setDefaultBackground(false);
        td.setBackgroundColor(Color.fromARGB(0, 0, 0, 0));
        td.setViewRange(2f);
        td.setPersistent(false);
        td.setTransformation(new Transformation(new Vector3f(), new Quaternionf(), new Vector3f(3f), new Quaternionf()));
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (td.isValid()) {
                td.setInterpolationDelay(0);
                td.setInterpolationDuration(24);
                td.setTransformation(new Transformation(new Vector3f(0f, 2.5f, 0f), new Quaternionf(),
                        new Vector3f(3f), new Quaternionf()));
            }
        }, 1L);
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (td.isValid()) {
                td.remove();
            }
        }, 28L);
    }

    // ================================================================== HASAR / SERSEMLEME / ÖFKE

    private void damageBoss(double amount) {
        hp = Math.max(0, hp - amount);
        updateBar();
        if (hp <= 0) {
            die();
        } else if (!enraged && hp <= maxHp * enrageThr) {
            enrage();
        }
    }

    private void stagger() {
        steps = null;
        staggerTicks = 55;
        Pose p = base();
        p.torsoPitch = -24f;
        p.headPitch = -38f;
        p.bodyY = -0.5f;
        p.lSP = -35f;
        p.rSP = -35f;
        p.lSR = 42f;
        p.rSR = 42f;
        p.lEl = -10f;
        p.rEl = -10f;
        p.core = 2.2f;
        model.pose(p, age);
        model.flush(yaw, 8);
        world.spawnParticle(Particle.SOUL, model.headWorld(pos, yaw), 20, 0.8, 0.8, 0.8, 0.08);
    }

    private void tickStagger() {
        staggerTicks--;
        if (staggerTicks % 8 == 0) {
            world.spawnParticle(Particle.SOUL, model.headWorld(pos, yaw), 6, 0.7, 0.5, 0.7, 0.03);
            world.spawnParticle(Particle.ELECTRIC_SPARK, model.headWorld(pos, yaw), 8, 0.8, 0.8, 0.8, 0.2);
        }
        if (staggerTicks == 0) {
            model.pose(base(), age);
            model.flush(yaw, 14);
            attackCd = 25;
        }
    }

    private void enrage() {
        enraged = true;
        if (bar != null) {
            bar.setColor(BarColor.RED);
        }
        updateBar();
        titleNear("§4§l⚡ ÖFKELENDİ ⚡", "§cKemik Golemi daha hızlı ve daha acımasız!", 5, 50, 20);
        sound(pos, Sound.ENTITY_ENDER_DRAGON_GROWL, 5f, 0.5f);
        sound(pos, Sound.ENTITY_WITHER_SPAWN, 3f, 0.8f);
        ringParticles(pos.clone().add(0, 0.4, 0), 5, Particle.SOUL_FIRE_FLAME, 40);
        shockwave(pos.clone(), 12, 0, 1.3, 0.7);
    }

    // ================================================================== ÖLÜM

    private void die() {
        state = State.DYING;
        dyingT = 0;
        steps = null;
        staggerTicks = 0;
        for (Crystal c : crystals.values()) {
            if (c.e.isValid()) {
                world.spawnParticle(Particle.EXPLOSION, c.e.getLocation().add(0, 1, 0), 2);
                c.e.remove();
            }
        }
        crystals.clear();
        if (bar != null) {
            bar.setTitle("§8§m      §r §4§l☠ §c§lKEMİK GOLEMİ YIKILIYOR §4§l☠ §8§m      ");
            bar.setProgress(0.0);
        }
        Pose p = base();
        p.bodyY = -1.2f;
        p.torsoPitch = 38f;
        p.headPitch = 42f;
        p.lSP = -20f;
        p.rSP = -20f;
        p.lSR = 30f;
        p.rSR = 30f;
        p.lLeg = 20f;
        p.rLeg = 20f;
        p.core = 2.4f;
        model.pose(p, age);
        model.flush(yaw, 30);
        sound(pos, Sound.ENTITY_IRON_GOLEM_DEATH, 5f, 0.4f);
        sound(pos, Sound.ENTITY_ENDER_DRAGON_GROWL, 5f, 0.4f);
        titleNear("§6§lZAFER!", "§7Kemik Golemi çöküyor...", 5, 50, 20);
    }

    private void tickDying() {
        dyingT++;
        Location head = model.headWorld(pos, yaw);
        if (dyingT < 80 && dyingT % 3 == 0) {
            Location jit = pos.clone().add((rnd.nextDouble() - 0.5) * 0.3, 0, (rnd.nextDouble() - 0.5) * 0.3);
            model.teleport(jit);
            world.spawnParticle(Particle.LARGE_SMOKE, head, 6, 1.2, 1.2, 1.2, 0.03);
            world.spawnParticle(Particle.SOUL, head, 5, 1.5, 1.5, 1.5, 0.05);
        }
        if (dyingT < 80 && dyingT % 7 == 0) {
            Location r = pos.clone().add((rnd.nextDouble() - 0.5) * 4, 1 + rnd.nextDouble() * 5, (rnd.nextDouble() - 0.5) * 4);
            world.spawnParticle(Particle.EXPLOSION, r, 1);
            sound(r, Sound.ENTITY_GENERIC_EXPLODE, 2.5f, 0.7f + rnd.nextFloat() * 0.5f);
        }
        if (dyingT == 40) {
            world.strikeLightningEffect(pos.clone().add(3, 0, 3));
            model.teleport(pos);
        }
        if (dyingT == 80) {
            model.teleport(pos);
            model.blast(rnd, yaw, 28);
            Location c = pos.clone().add(0, 4, 0);
            sound(pos, Sound.ENTITY_GENERIC_EXPLODE, 6f, 0.5f);
            sound(pos, Sound.ENTITY_WITHER_BREAK_BLOCK, 5f, 0.5f);
            sound(pos, Sound.ENTITY_LIGHTNING_BOLT_THUNDER, 5f, 0.7f);
            world.spawnParticle(Particle.EXPLOSION_EMITTER, c, 6, 2.5, 2.5, 2.5, 0);
            world.spawnParticle(Particle.TOTEM_OF_UNDYING, c, 200, 3, 3, 3, 0.5);
            world.spawnParticle(Particle.SCULK_SOUL, c, 80, 3, 3, 3, 0.1);
            world.spawnParticle(Particle.FIREWORK, c, 120, 3, 3, 3, 0.3);
            world.strikeLightningEffect(pos);
            giveRewards();
        }
        if (dyingT > 80 && dyingT < 108 && dyingT % 2 == 0) {
            world.spawnParticle(Particle.SOUL, pos.clone().add(0, 3, 0), 12, 4, 3, 4, 0.1);
        }
        if (dyingT >= 112) {
            cleanup();
        }
    }

    private void giveRewards() {
        List<Player> who = new ArrayList<>();
        for (UUID id : participants) {
            Player p = Bukkit.getPlayer(id);
            if (p != null && p.isOnline()) {
                who.add(p);
            }
        }
        if (who.isEmpty()) {
            for (Player p : world.getPlayers()) {
                if (p.getLocation().distance(pos) < 60) {
                    who.add(p);
                }
            }
        }
        int xp = plugin.getConfig().getInt("rewards.xp", 0);
        List<String> items = plugin.getConfig().getStringList("rewards.items");
        List<String> cmds = plugin.getConfig().getStringList("rewards.commands");
        for (Player p : who) {
            p.sendTitle("§6§l★ ZAFER ★", "§7Kemik Golemi'ni yendin!", 5, 70, 25);
            sound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1f, 0.8f);
            if (xp > 0) {
                p.giveExp(xp);
            }
            for (String s : items) {
                String[] parts = s.split(":");
                Material m = Material.matchMaterial(parts[0].trim());
                if (m == null) {
                    plugin.getLogger().warning("rewards.items içinde bilinmeyen malzeme: " + s);
                    continue;
                }
                int amt = 1;
                if (parts.length > 1) {
                    try {
                        amt = Math.max(1, Integer.parseInt(parts[1].trim()));
                    } catch (NumberFormatException ignored) {
                        amt = 1;
                    }
                }
                Map<Integer, ItemStack> left = p.getInventory().addItem(new ItemStack(m, amt));
                for (ItemStack rest : left.values()) {
                    world.dropItemNaturally(p.getLocation(), rest);
                }
            }
            for (String cmd : cmds) {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd.replace("%player%", p.getName()));
            }
        }
        for (int i = 0; i < 8; i++) {
            ExperienceOrb orb = world.spawn(pos.clone().add(0, 2, 0), ExperienceOrb.class);
            orb.setExperience(40);
        }
        Bukkit.broadcastMessage("§8[§5KemikGolem§8] §6Kemik Golemi yenildi! §7(" + who.size() + " savaşçı ödül aldı)");
    }

    // ================================================================== CAN BARI

    private String barTitle() {
        String name = enraged ? "§4§lKEMİK GOLEMİ" : "§d§lKEMİK GOLEMİ";
        String sk = enraged ? "§4§l☠" : "§5§l☠";
        return "§8§m       §r " + sk + " " + name + " " + sk + " §8§m       §r  §c❤ §f"
                + (int) Math.ceil(hp) + "§7/§f" + (int) maxHp
                + (enraged ? " §4§l⚡" : "");
    }

    private void updateBar() {
        if (bar == null || state == State.DYING) {
            return;
        }
        bar.setTitle(barTitle());
        if (state == State.ACTIVE) {
            bar.setProgress(Math.max(0.0, Math.min(1.0, hp / maxHp)));
        }
    }

    private void updateBarPlayers() {
        if (bar == null) {
            return;
        }
        for (Player p : new ArrayList<>(bar.getPlayers())) {
            if (!p.isOnline() || p.getWorld() != world || p.getLocation().distance(pos) > barRange) {
                bar.removePlayer(p);
            }
        }
        for (Player p : world.getPlayers()) {
            if (p.getLocation().distance(pos) <= barRange) {
                bar.addPlayer(p);
            }
        }
    }

    // ================================================================== yardımcılar

    private void sound(Location l, Sound s, float vol, float pitch) {
        world.playSound(l, s, vol, pitch);
    }

    private void titleNear(String title, String sub, int in, int stay, int out) {
        for (Player p : world.getPlayers()) {
            if (p.getLocation().distance(origin) < 100) {
                p.sendTitle(title, sub, in, stay, out);
            }
        }
    }

    private void actionBar(Player p, String msg) {
        p.spigot().sendMessage(ChatMessageType.ACTION_BAR, new TextComponent(msg));
    }
}
