package me.kemikgolem;

import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Golemin görsel gövdesi: BlockDisplay / ItemDisplay parçalarından oluşur.
 * Pozlar istemci tarafında interpolasyonla yumuşatılır (setInterpolationDuration).
 * Model uzayı: +Z ileri, +X boss'un solu, +Y yukarı. Zemin y=0.
 */
final class GolemModel {

    static final class Part {
        final Display entity;
        final boolean block;
        final boolean orbit;
        final Vector3f c = new Vector3f();
        final Quaternionf r = new Quaternionf();
        final Vector3f s = new Vector3f(0.01f);

        Part(Display entity, boolean block, boolean orbit) {
            this.entity = entity;
            this.block = block;
            this.orbit = orbit;
        }
    }

    private static Method teleportDurationMethod;
    private static boolean teleportDurationLooked;

    private final World world;
    private final float skullScale;
    private final boolean flip;
    private final List<Part> parts = new ArrayList<>();

    private Part pelvis, chest, spine, core, head, padL, padR;
    private Part upL, upR, foL, foR, fiL, fiR, fsL, fsR, legL, legR, ftL, ftR;
    private final Part[] ribs = new Part[4];
    private final Part[] orbit = new Part[6];

    private final Vector3f headC = new Vector3f();
    private final Quaternionf headR = new Quaternionf();
    private float lastBodyY;
    private Location lastLoc;

    GolemModel(Location loc, float skullScale, boolean flip) {
        this.world = loc.getWorld();
        this.skullScale = skullScale;
        this.flip = flip;

        pelvis = block(loc, Material.POLISHED_BLACKSTONE_BRICKS, false);
        chest = block(loc, Material.DEEPSLATE_BRICKS, false);
        spine = block(loc, Material.BONE_BLOCK, false);
        for (int i = 0; i < ribs.length; i++) {
            ribs[i] = block(loc, Material.BONE_BLOCK, false);
        }
        core = block(loc, Material.SEA_LANTERN, true);
        padL = item(loc, Material.WITHER_SKELETON_SKULL, false, false);
        padR = item(loc, Material.WITHER_SKELETON_SKULL, false, false);
        upL = block(loc, Material.BONE_BLOCK, false);
        upR = block(loc, Material.BONE_BLOCK, false);
        foL = block(loc, Material.BONE_BLOCK, false);
        foR = block(loc, Material.BONE_BLOCK, false);
        fiL = block(loc, Material.POLISHED_BLACKSTONE_BRICKS, false);
        fiR = block(loc, Material.POLISHED_BLACKSTONE_BRICKS, false);
        fsL = item(loc, Material.SKELETON_SKULL, false, false);
        fsR = item(loc, Material.SKELETON_SKULL, false, false);
        legL = block(loc, Material.BONE_BLOCK, false);
        legR = block(loc, Material.BONE_BLOCK, false);
        ftL = block(loc, Material.POLISHED_BLACKSTONE_BRICKS, false);
        ftR = block(loc, Material.POLISHED_BLACKSTONE_BRICKS, false);
        head = item(loc, Material.SKELETON_SKULL, true, false);
        for (int i = 0; i < orbit.length; i++) {
            orbit[i] = item(loc, i % 2 == 0 ? Material.SKELETON_SKULL : Material.WITHER_SKELETON_SKULL, false, true);
        }
        pose(Pose.neutral(), 0f);
    }

    // ------------------------------------------------------------------ spawn helpers

    private Part block(Location loc, Material m, boolean bright) {
        BlockDisplay d = world.spawn(loc, BlockDisplay.class);
        d.setBlock(m.createBlockData());
        common(d, bright);
        Part p = new Part(d, true, false);
        parts.add(p);
        return p;
    }

    private Part item(Location loc, Material m, boolean glowOutline, boolean orbitPart) {
        ItemDisplay d = world.spawn(loc, ItemDisplay.class);
        d.setItemStack(new ItemStack(m));
        d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.HEAD);
        common(d, false);
        if (glowOutline) {
            d.setGlowing(true);
            d.setGlowColorOverride(Color.AQUA);
        }
        Part p = new Part(d, false, orbitPart);
        parts.add(p);
        return p;
    }

    private static void common(Display d, boolean bright) {
        d.setPersistent(false);
        d.setViewRange(2.5f);
        d.setBillboard(Display.Billboard.FIXED);
        if (bright) {
            d.setBrightness(new Display.Brightness(15, 15));
        }
        smooth(d);
    }

    /** Display#setTeleportDuration her sürümde aynı olmayabilir; yansıma ile güvenli çağır. */
    static void smooth(Display d) {
        try {
            if (!teleportDurationLooked) {
                teleportDurationLooked = true;
                teleportDurationMethod = Display.class.getMethod("setTeleportDuration", int.class);
            }
            if (teleportDurationMethod != null) {
                teleportDurationMethod.invoke(d, 2);
            }
        } catch (Throwable ignored) {
            teleportDurationMethod = null;
        }
    }

    // ------------------------------------------------------------------ math helpers

    private static float rad(float deg) {
        return (float) Math.toRadians(deg);
    }

    private static Vector3f off(Vector3f base, Quaternionf q, float x, float y, float z) {
        return q.transform(new Vector3f(x, y, z)).add(base);
    }

    private float sk(float worldWidth) {
        return worldWidth * 2f * skullScale;
    }

    private static void set(Part p, Vector3f center, Quaternionf rot, float sx, float sy, float sz) {
        p.c.set(center);
        p.r.set(rot);
        p.s.set(sx, sy, sz);
    }

    private static Quaternionf yawQ(float yawDeg) {
        return new Quaternionf().rotateY((float) Math.toRadians(-yawDeg));
    }

    // ------------------------------------------------------------------ pose

    /** Duruşu hesaplar (henüz istemciye göndermez; flush ile gönderilir). */
    void pose(Pose p, float time) {
        lastBodyY = p.bodyY;
        Vector3f root = new Vector3f(0f, p.bodyY, 0f);
        Quaternionf id = new Quaternionf();

        set(pelvis, off(root, id, 0f, 3.1f, 0f), id, 2.9f, 0.9f, 1.6f);

        Quaternionf tr = new Quaternionf()
                .rotateY(rad(p.torsoYaw))
                .rotateZ(rad(p.torsoRoll))
                .rotateX(rad(p.torsoPitch));
        Vector3f w = new Vector3f(root).add(0f, 3.5f, 0f);

        set(chest, off(w, tr, 0f, 1.25f, 0f), tr, 3.2f, 2.5f, 2.0f);
        set(spine, off(w, tr, 0f, 1.25f, 1.05f), tr, 0.4f, 2.3f, 0.35f);
        for (int i = 0; i < ribs.length; i++) {
            set(ribs[i], off(w, tr, 0f, 0.5f + 0.55f * i, 1.08f), tr, 2.7f, 0.2f, 0.35f);
        }
        float cs = 0.8f * p.core;
        set(core, off(w, tr, 0f, 1.3f, 0.9f), tr, cs, cs, 0.5f);

        // kafa
        Vector3f neck = off(w, tr, 0f, 2.5f, 0f);
        Quaternionf hr = new Quaternionf(tr).rotateY(rad(p.headYaw)).rotateX(rad(p.headPitch));
        headC.set(off(neck, hr, 0f, 1.0f, 0.15f));
        headR.set(hr);
        Quaternionf hr2 = new Quaternionf(hr);
        if (flip) {
            hr2.rotateY((float) Math.PI);
        }
        set(head, headC, hr2, sk(2.3f), sk(2.3f), sk(2.3f));

        arm(1, w, tr, p.lSP, p.lSR, p.lEl, upL, foL, fiL, fsL, padL);
        arm(-1, w, tr, p.rSP, p.rSR, p.rEl, upR, foR, fiR, fsR, padR);
        leg(1, root, p.lLeg, legL, ftL);
        leg(-1, root, p.rLeg, legR, ftR);
    }

    private void arm(int side, Vector3f w, Quaternionf tr, float sp, float sr, float el,
                     Part up, Part fo, Part fi, Part fs, Part pad) {
        Vector3f shoulder = off(w, tr, side * 2.15f, 2.0f, 0f);
        Quaternionf rs = new Quaternionf(tr).rotateZ(rad(side * sr)).rotateX(rad(-sp));
        set(up, off(shoulder, rs, 0f, -0.85f, 0f), rs, 1.15f, 1.8f, 1.15f);

        Vector3f elbow = off(shoulder, rs, 0f, -1.7f, 0f);
        Quaternionf re = new Quaternionf(rs).rotateX(rad(-el));
        set(fo, off(elbow, re, 0f, -0.85f, 0f), re, 1.25f, 1.8f, 1.25f);

        Vector3f wrist = off(elbow, re, 0f, -1.75f, 0f);
        set(fi, off(wrist, re, 0f, -0.6f, 0f), re, 1.9f, 1.7f, 1.9f);

        Quaternionf rsk = new Quaternionf(re);
        if (flip) {
            rsk.rotateY((float) Math.PI);
        }
        set(fs, off(wrist, re, 0f, -0.6f, 1.05f), rsk, sk(1.5f), sk(1.5f), sk(1.5f));

        Quaternionf rp = new Quaternionf(tr);
        if (flip) {
            rp.rotateY((float) Math.PI);
        }
        set(pad, off(shoulder, tr, side * 0.25f, 0.8f, 0f), rp, sk(1.7f), sk(1.7f), sk(1.7f));
    }

    private void leg(int side, Vector3f root, float pitch, Part leg, Part foot) {
        Vector3f hip = new Vector3f(root).add(side * 0.85f, 2.95f, 0f);
        Quaternionf rl = new Quaternionf().rotateX(rad(-pitch));
        set(leg, off(hip, rl, 0f, -1.4f, 0f), rl, 1.4f, 2.8f, 1.4f);
        set(foot, off(hip, rl, 0f, -2.7f, 0.4f), rl, 1.6f, 0.55f, 2.3f);
    }

    // ------------------------------------------------------------------ flush

    private void flushPart(Part p, Quaternionf yq, int duration) {
        Quaternionf full = new Quaternionf(yq).mul(p.r);
        Vector3f t = yq.transform(new Vector3f(p.c));
        if (p.block) {
            Vector3f half = full.transform(new Vector3f(p.s).mul(0.5f));
            t.sub(half);
        }
        Display d = p.entity;
        d.setInterpolationDelay(0);
        d.setInterpolationDuration(duration);
        d.setTransformation(new Transformation(t, full, new Vector3f(p.s), new Quaternionf()));
    }

    /** Orbit dışındaki tüm parçaları istemciye gönderir. */
    void flush(float yaw, int duration) {
        Quaternionf yq = yawQ(yaw);
        for (Part p : parts) {
            if (!p.orbit) {
                flushPart(p, yq, duration);
            }
        }
    }

    void flushAll(float yaw, int duration) {
        Quaternionf yq = yawQ(yaw);
        for (Part p : parts) {
            flushPart(p, yq, duration);
        }
    }

    /** Gövdenin etrafında dönen küçük kafatasları. */
    void orbitTick(float yaw, float time, int duration) {
        Quaternionf yq = yawQ(yaw);
        for (int i = 0; i < orbit.length; i++) {
            Part p = orbit[i];
            float a = time + i * (float) (Math.PI * 2.0 / orbit.length);
            p.c.set((float) Math.cos(a) * 3.7f,
                    4.7f + lastBodyY + (float) Math.sin(time * 0.7f + i) * 0.5f,
                    (float) Math.sin(a) * 3.7f);
            p.r.identity().rotateY(-a + (flip ? (float) Math.PI : 0f));
            p.s.set(sk(0.9f));
            flushPart(p, yq, duration);
        }
    }

    // ------------------------------------------------------------------ özel animasyonlar

    /** Montaj animasyonu için parçaları etrafa saçar (hemen gönderir). */
    void scatter(Random rnd, float yaw) {
        for (Part p : parts) {
            if (p.orbit) {
                p.s.set(0.01f);
                continue;
            }
            Vector3f dir = new Vector3f(rnd.nextFloat() - 0.5f, 0f, rnd.nextFloat() - 0.5f);
            if (dir.lengthSquared() < 0.001f) {
                dir.set(1f, 0f, 0f);
            }
            dir.normalize().mul(5f + rnd.nextFloat() * 6f);
            p.c.add(dir.x, 3f + rnd.nextFloat() * 7f, dir.z);
            p.r.rotateXYZ(rnd.nextFloat() * 6f, rnd.nextFloat() * 6f, rnd.nextFloat() * 6f);
            p.s.mul(0.6f);
        }
        flushAll(yaw, 0);
    }

    /** Ölüm patlaması: parçalar dışarı savrulur ve küçülür. */
    void blast(Random rnd, float yaw, int duration) {
        for (Part p : parts) {
            Vector3f dir = new Vector3f(p.c.x, 0f, p.c.z);
            if (dir.lengthSquared() < 0.01f) {
                dir.set(rnd.nextFloat() - 0.5f, 0f, rnd.nextFloat() - 0.5f);
            }
            dir.normalize().mul(5f + rnd.nextFloat() * 8f);
            p.c.add(dir.x, 2f + rnd.nextFloat() * 9f, dir.z);
            p.r.rotateXYZ(rnd.nextFloat() * 9f, rnd.nextFloat() * 9f, rnd.nextFloat() * 9f);
            p.s.mul(0.15f);
        }
        flushAll(yaw, duration);
    }

    /** Tüm parçaları boss konumuna ışınlar (Display teleport interpolasyonu varsa yumuşak). */
    void teleport(Location loc) {
        if (lastLoc != null && lastLoc.getX() == loc.getX() && lastLoc.getY() == loc.getY()
                && lastLoc.getZ() == loc.getZ()) {
            return;
        }
        lastLoc = loc.clone();
        Location l = loc.clone();
        l.setYaw(0f);
        l.setPitch(0f);
        for (Part p : parts) {
            p.entity.teleport(l);
        }
    }

    /** Kafanın dünya konumuna göre gözlerin yeri (parçacık efekti için). */
    Location eyeWorld(Location base, float yaw, int side) {
        Vector3f v = new Vector3f(side * 0.5f, 0.1f, 1.2f);
        headR.transform(v);
        v.add(headC);
        yawQ(yaw).transform(v);
        return new Location(world, base.getX() + v.x, base.getY() + v.y, base.getZ() + v.z);
    }

    Location headWorld(Location base, float yaw) {
        Vector3f v = new Vector3f(headC);
        yawQ(yaw).transform(v);
        return new Location(world, base.getX() + v.x, base.getY() + v.y, base.getZ() + v.z);
    }

    void remove() {
        for (Part p : parts) {
            if (p.entity.isValid()) {
                p.entity.remove();
            }
        }
        parts.clear();
    }
}
