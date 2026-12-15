package io.github.highverve.villagesrebuilt.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

/**
 * An omen's rain, drawn here rather than sent particle by particle: the server says what's falling over which village
 * and for how long, and the particles come down around the camera, wherever it is (a camera view over the village
 * gets the rain too), as long as the camera's over that village. The same few particles either way.
 */
final class OmenRainClient {
    private OmenRainClient() {
    }

    private record Rain(String kind, int x, int z, int r, long until, int length) {
    }

    private static final List<Rain> RAINS = new ArrayList<>();

    static void receive(Net.OmenRain o) {
        Minecraft mc = Minecraft.getInstance();
        long now = mc.level == null ? 0 : mc.level.getGameTime();
        RAINS.removeIf(r -> r.x() == o.x() && r.z() == o.z());
        if (!o.kind().isEmpty() && o.ticks() > 0) {
            RAINS.add(new Rain(o.kind(), o.x(), o.z(), o.r(), now + o.ticks(), Math.max(o.ticks(), o.length())));
        }
    }

    static void tick() {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) {
            RAINS.clear();
            return;
        }
        if (RAINS.isEmpty() || mc.isPaused()) {
            return;
        }
        long now = level.getGameTime();
        RAINS.removeIf(r -> now >= r.until() || now < r.until() - 24000L * 2);
        if (now % 5 != 0) {
            return;
        }
        Vec3 cam = mc.gameRenderer.getMainCamera().getPosition();
        // a camera view looks over more of the village: the same particles, spread wider
        double spread = mc.getCameraEntity() != mc.player ? 32 : 20;
        for (Rain r : RAINS) {
            if (Math.hypot(cam.x - r.x(), cam.z - r.z()) > r.r() + 16) {
                continue;
            }
            fall(level, r, cam, spread, now);
        }
    }

    private static void fall(ClientLevel level, Rain r, Vec3 cam, double spread, long now) {
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        int n = r.kind().equals("glyphs") ? 22 : 14; // glyphs live short lives: more of them
        if (r.kind().equals("omen") && r.length() > 0) {
            // the haze thickens: half as much in its first third, then as much, then twice as much at the end
            double done = 1 - (double) (r.until() - now) / r.length();
            n = done < 1 / 3.0 ? n / 2 : done < 2 / 3.0 ? n : n * 2;
        }
        for (int i = 0; i < n; i++) {
            double x = cam.x + rnd.nextDouble(-spread, spread), z = cam.z + rnd.nextDouble(-spread, spread);
            if (Math.hypot(x - r.x(), z - r.z()) > r.r() + 8) {
                continue; // over the village only
            }
            int ground = level.getHeight(Heightmap.Types.MOTION_BLOCKING, (int) Math.floor(x), (int) Math.floor(z));
            double y = Math.max(ground, Math.min(cam.y, ground + 12)) + rnd.nextDouble(4, 12);
            switch (r.kind()) {
                case "silver" -> add(level, ParticleTypes.END_ROD, x, y - 2, z, 0, -0.06, 0);
                case "glints" -> add(level, ParticleTypes.WAX_ON, x, y - 2, z, 0, -0.05, 0);
                case "petals" -> add(level, ParticleTypes.CHERRY_LEAVES, x, y + 3, z, 0, 0, 0);
                case "ash" -> add(level, ParticleTypes.ASH, x, y - 1, z, 0, 0, 0);
                case "white_ash" -> add(level, ParticleTypes.WHITE_ASH, x, y - 1, z, 0, 0, 0);
                case "tears" -> add(level, ParticleTypes.FALLING_OBSIDIAN_TEAR, x, y + 3, z, 0, 0, 0);
                case "omen" -> { // a purple haze hanging low over the village
                    double low = ground + rnd.nextDouble(0.5, 7);
                    add(level, rnd.nextInt(3) == 0 ? ParticleTypes.WITCH : ParticleTypes.RAID_OMEN, x, low, z, 0, 0, 0);
                    if (rnd.nextInt(4) == 0) {
                        add(level, ParticleTypes.REVERSE_PORTAL, x, low, z, 0, -0.02, 0);
                    }
                }
                case "glyphs" -> {
                    // a glyph goes from (its point + its motion) to a little below its point over its short life:
                    // started at the ground and pointed well up, it climbs about four blocks
                    double top = ground + 5.5 + rnd.nextDouble(0, 1.5);
                    add(level, ParticleTypes.ENCHANT, x, top, z, rnd.nextDouble(-0.4, 0.4), -(top - ground - 0.2), rnd.nextDouble(-0.4, 0.4));
                }
                default -> {
                }
            }
        }
    }

    private static void add(ClientLevel level, ParticleOptions o, double x, double y, double z, double dx, double dy, double dz) {
        level.addParticle(o, x, y, z, dx, dy, dz);
    }
}
