package io.github.highverve.villagesrebuilt.ui;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Marker;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.glfw.GLFW;

/**
 * Client only: the Ledger's camera views. The camera leaves the player (who stays put, seen from outside) for an
 * invisible point that circles a building from above, tours the village's buildings, or looks down on the village
 * from high up. The HUD is hidden meanwhile. Moving the mouse takes over the circling (smoothed, like the cinematic
 * camera), the wheel zooms; a click, Esc or a movement key ends it, and the Ledger opens again where it was.
 */
final class CameraView {
    private CameraView() {
    }

    private static final int ORBIT = 0, TOUR = 1, ABOVE = 2, FOLLOW = 3;
    /** The one followed (FOLLOW). */
    private static net.minecraft.world.entity.Entity follow;
    private static final long TOUR_HOLD = 6000, IDLE = 3000;

    private static boolean active;
    private static int mode;
    private static Screen back;
    /**
     * The screen to go back to once the view is over, a few frames on: the game's camera only catches up with the
     * player's own view at the next frame, and Spatial GUI hangs a screen where the camera looks as it opens.
     */
    private static Screen reopen;
    private static int reopenIn;
    private static Marker cam;
    private static boolean hudWas;
    private static long mouseAt;
    /** The zoom the player chose (kept from building to building on a tour), and whether they tilted the view. */
    private static double zoom = 1;
    private static boolean tilted;
    private static CameraType typeWas;
    private static float yawWas, pitchWas, healthWas;
    /** Each place to look at: centre x, y, z, distance, pitch. */
    private static List<double[]> targets = new ArrayList<>();
    private static int idx;
    private static long last, idxAt;
    private static double yaw, pitch, dist, cx, cy, cz, tYaw, tPitch, tDist, spun, spin;
    private static boolean manual;

    static void register() {
        NeoForge.EVENT_BUS.addListener(RenderFrameEvent.Pre.class, e -> frame());
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGH, false, InputEvent.MouseButton.Pre.class, e -> {
            if (active && Minecraft.getInstance().screen == null) {
                e.setCanceled(true);
                if (e.getAction() == GLFW.GLFW_PRESS) {
                    end(true);
                }
            }
        });
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGH, false, InputEvent.InteractionKeyMappingTriggered.class, e -> {
            if (active) {
                e.setCanceled(true);
                e.setSwingHand(false);
            }
        });
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGH, false, InputEvent.MouseScrollingEvent.class, e -> {
            if (active) {
                e.setCanceled(true);
                tDist = clampDist(tDist * (e.getScrollDeltaY() > 0 ? 0.88 : 1.14));
                zoom = tDist / targets.get(Math.min(idx, targets.size() - 1))[3];
            }
        });
        NeoForge.EVENT_BUS.addListener(InputEvent.Key.class, e -> {
            if (!active || e.getAction() != GLFW.GLFW_PRESS) {
                return;
            }
            var o = Minecraft.getInstance().options;
            int k = e.getKey(), s = e.getScanCode();
            if (k == GLFW.GLFW_KEY_ESCAPE || o.keyUp.matches(k, s) || o.keyDown.matches(k, s) || o.keyLeft.matches(k, s)
                    || o.keyRight.matches(k, s) || o.keyJump.matches(k, s) || o.keyShift.matches(k, s)) {
                end(true);
            }
        });
        NeoForge.EVENT_BUS.addListener(ScreenEvent.Opening.class, e -> {
            if (!active) {
                return;
            }
            if (e.getNewScreen() instanceof PauseScreen) {
                e.setCanceled(true); // Esc ends the view instead
                end(true);
            } else {
                end(false);
            }
        });
        NeoForge.EVENT_BUS.addListener(ClientPlayerNetworkEvent.LoggingOut.class, e -> {
            active = false;
            cam = null;
            back = null;
        });
    }

    // ---------------------------------------------------------------- starting

    /** "o:x0,y0,z0,x1,y1,z1" a building; "t:box;box;..." a tour; "v:x,y,z,r" the village from above. */
    static void start(String spec, Screen from) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || active || spec.length() < 2) {
            return;
        }
        long[] marks = new long[0];
        int hash = spec.indexOf('#');
        if (hash >= 0) {
            String[] ps = spec.substring(hash + 1).split(";");
            List<Long> l = new ArrayList<>();
            for (String s : ps) {
                String[] f = s.split(",");
                if (f.length == 3) {
                    try {
                        l.add(BlockPos.asLong(Integer.parseInt(f[0]), Integer.parseInt(f[1]), Integer.parseInt(f[2])));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            marks = l.stream().mapToLong(Long::longValue).toArray();
            spec = spec.substring(0, hash);
        }
        List<double[]> ts = new ArrayList<>();
        int m;
        try {
            String body = spec.substring(2);
            if (spec.startsWith("o:")) {
                m = ORBIT;
                ts.add(box(body));
            } else if (spec.startsWith("t:")) {
                m = TOUR;
                for (String b : body.split(";")) {
                    if (!b.isBlank()) {
                        ts.add(box(b));
                    }
                }
            } else if (spec.startsWith("e:")) {
                m = FOLLOW;
                net.minecraft.world.entity.Entity e = mc.level.getEntity(Integer.parseInt(body.trim()));
                if (e == null || !e.isAlive()) {
                    VillagesRebuiltLedgerScreen.notice("Too far away to view from here.", 0xFF9090);
                    return;
                }
                follow = e;
                ts.add(new double[] {e.getX(), e.getY() + e.getBbHeight() * 0.6, e.getZ(), 7, 25});
            } else if (spec.startsWith("v:")) {
                m = ABOVE;
                String[] f = body.split(",");
                double r = Double.parseDouble(f[3]);
                ts.add(new double[] {Double.parseDouble(f[0]) + 0.5, Double.parseDouble(f[1]), Double.parseDouble(f[2]) + 0.5,
                        Math.max(60, r * 1.6 + 20), 89.9});
            } else {
                return;
            }
        } catch (RuntimeException ex) {
            return;
        }
        double reach = mc.options.getEffectiveRenderDistance() * 16 - 8;
        ts.removeIf(t -> Math.hypot(t[0] - mc.player.getX(), t[2] - mc.player.getZ()) > reach);
        if (ts.isEmpty()) {
            VillagesRebuiltLedgerScreen.notice("Too far away to view from here.", 0xFF9090);
            return;
        }
        mode = m;
        targets = ts;
        ClientUi.highlight(marks);
        zoom = 1;
        tilted = false;
        idx = 0;
        double[] t = ts.get(0);
        cx = t[0];
        cy = t[1];
        cz = t[2];
        dist = tDist = t[3];
        pitch = tPitch = t[4];
        // start from behind the player's own view of it, turning
        yaw = tYaw = Math.toDegrees(Math.atan2(-(t[0] - mc.player.getX()), t[2] - mc.player.getZ()));
        spun = 0;
        spin = m == ORBIT ? 360.0 / 14 : m == TOUR ? 18 : m == FOLLOW ? 360.0 / 30 : 360.0 / 45;
        manual = false;
        back = from;
        typeWas = mc.options.getCameraType();
        yawWas = mc.player.getYRot();
        pitchWas = mc.player.getXRot();
        healthWas = mc.player.getHealth();
        hudWas = mc.options.hideGui;
        mc.setScreen(null);
        mc.options.hideGui = true;
        mc.options.setCameraType(CameraType.FIRST_PERSON);
        mc.player.setXRot(0);
        mc.player.xRotO = 0;
        cam = new Marker(EntityType.MARKER, mc.level);
        last = idxAt = net.minecraft.Util.getMillis();
        active = true;
        place();
        mc.setCameraEntity(cam);
    }

    private static double[] box(String s) {
        String[] f = s.split(",");
        double x0 = Double.parseDouble(f[0]), y0 = Double.parseDouble(f[1]), z0 = Double.parseDouble(f[2]);
        double x1 = Double.parseDouble(f[3]), y1 = Double.parseDouble(f[4]), z1 = Double.parseDouble(f[5]);
        double w = Math.max(x1 - x0, z1 - z0) + 1, h = y1 - y0 + 1;
        return new double[] {(x0 + x1 + 1) / 2, y0 + h * 0.35, (z0 + z1 + 1) / 2,
                Math.max(12, Math.min(90, w * 1.2 + h * 0.5 + 6)), 35};
    }

    private static double clampDist(double d) {
        double base = targets.isEmpty() ? 20 : targets.get(Math.min(idx, targets.size() - 1))[3];
        double lo = mode == FOLLOW ? 1.2 : Math.max(4, base * 0.35); // following someone: right up close
        return Math.max(lo, Math.min(base * 2.5, d));
    }

    // ---------------------------------------------------------------- every frame

    static boolean isActive() {
        return active;
    }

    private static void frame() {
        if (reopen != null && --reopenIn <= 0) {
            Minecraft rc = Minecraft.getInstance();
            if (rc.screen == null && rc.player != null) {
                rc.setScreen(reopen);
            }
            reopen = null;
        }
        if (!active) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || cam == null || cam.level() != mc.level || !mc.player.isAlive()) {
            end(false);
            return;
        }
        if (mc.player.getHealth() < healthWas) {
            end(false); // hurt: back to it
            return;
        }
        if (mc.getCameraEntity() != cam) {
            mc.setCameraEntity(cam);
        }
        long now = net.minecraft.Util.getMillis();
        double dt = Math.min(0.1, (now - last) / 1000.0);
        last = now;
        // the mouse turns the player: that turning goes to the view instead
        float dy = mc.player.getYRot() - yawWas, dp = mc.player.getXRot();
        if (Math.abs(dy) > 0.001 || Math.abs(dp) > 0.001) {
            manual = true;
            mouseAt = now;
            spun = 0; // a full turn more once it carries on by itself
            tilted |= Math.abs(dp) > 0.001;
            tYaw += dy;
            tPitch = Math.max(mode == ABOVE ? 30 : 5, Math.min(mode == ABOVE ? 89.9 : 85, tPitch + dp));
            mc.player.setYRot(yawWas);
            mc.player.yRotO = yawWas;
            mc.player.setXRot(0);
            mc.player.xRotO = 0;
        }
        if (manual && now - mouseAt > IDLE) {
            manual = false; // left alone a while: carry on turning from here
        }
        if (!manual) {
            tYaw += spin * dt;
            spun += spin * dt;
        }
        if (mode == TOUR && now - idxAt > TOUR_HOLD) {
            idx++;
            idxAt = now;
            if (idx >= targets.size()) {
                end(true);
                return;
            }
            double[] t = targets.get(idx);
            tDist = clampDist(t[3] * zoom);
            if (!tilted) {
                tPitch = t[4];
            }
        }
        double[] t = targets.get(Math.min(idx, targets.size() - 1));
        double k = 1 - Math.exp(-dt * 4.5), kc = 1 - Math.exp(-dt * 2.2);
        if (mode == FOLLOW) {
            if (follow == null || !follow.isAlive() || follow.level() != mc.level || follow.isRemoved()) {
                end(true); // gone (out of sight, or dead)
                return;
            }
            float pt = mc.getTimer().getGameTimeDeltaPartialTick(true);
            var at = follow.getPosition(pt);
            t[0] = at.x;
            t[1] = at.y + follow.getBbHeight() * 0.6;
            t[2] = at.z;
            kc = 1 - Math.exp(-dt * 9); // keep up with them
        }
        yaw += (tYaw - yaw) * k;
        pitch += (tPitch - pitch) * k;
        dist += (tDist - dist) * k;
        cx += (t[0] - cx) * kc;
        cy += (t[1] - cy) * kc;
        cz += (t[2] - cz) * kc;
        place();
        // inside a hill or a wall: tilt up over it
        BlockPos at = BlockPos.containing(cam.getX(), cam.getY(), cam.getZ());
        if (!mc.level.getBlockState(at).getCollisionShape(mc.level, at).isEmpty() && tPitch < 80) {
            tPitch = Math.min(80, tPitch + 25 * dt);
        }
    }

    private static void place() {
        double ry = Math.toRadians(yaw), rp = Math.toRadians(pitch);
        double lx = -Math.sin(ry) * Math.cos(rp), ly = -Math.sin(rp), lz = Math.cos(ry) * Math.cos(rp);
        double x = cx - lx * dist, y = cy - ly * dist, z = cz - lz * dist;
        cam.setPos(x, y, z);
        cam.xo = cam.xOld = x;
        cam.yo = cam.yOld = y;
        cam.zo = cam.zOld = z;
        cam.setYRot((float) yaw);
        cam.setXRot((float) pitch);
        cam.yRotO = (float) yaw;
        cam.xRotO = (float) pitch;
    }

    // ---------------------------------------------------------------- ending

    private static void end(boolean reopen) {
        if (!active) {
            return;
        }
        active = false;
        follow = null;
        ClientUi.highlight(new long[0]);
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.setCameraEntity(mc.player);
            mc.player.setYRot(yawWas);
            mc.player.yRotO = yawWas;
            mc.player.setXRot(pitchWas);
            mc.player.xRotO = pitchWas;
            mc.player.setYHeadRot(yawWas);
            mc.player.yHeadRotO = yawWas;
            mc.player.yBodyRot = yawWas;
        }
        mc.options.hideGui = hudWas;
        if (typeWas != null) {
            mc.options.setCameraType(typeWas);
        }
        Screen to = back;
        back = null;
        cam = null;
        if (reopen && to != null && mc.player != null) {
            CameraView.reopen = to;
            reopenIn = 3;
        }
    }
}
