package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;

/**
 * Everyday village life: a welcome back after a long absence, sheltering from rain and storms (guards stay out),
 * a midday meal at the bell, villagers trading goods with each other, and friends dropping by the player's home.
 */
final class Social {
    private static final Random RNG = new Random();

    private static final class Walk {
        UUID a, b;
        long start;
        String kind; // trade, visit
    }

    private static final List<Walk> WALKS = new ArrayList<>();
    private static final Set<String> DONE = new HashSet<>();
    private static final Map<String, Long> RETURNED = new HashMap<>(); // player|village -> days away (today only)

    private Social() {
    }

    static void clear() {
        WALKS.clear();
        DONE.clear();
        RETURNED.clear();
    }

    // ---- helpers

    static boolean busy(Villager v) {
        return v.isSleeping() || v.isTrading() || Orders.has(v.getUUID()) || Kids.active(v.getUUID()) || Votes.atVote(v.getUUID())
                || Escort.active(v.getUUID()) || Threats.hiding(v);
    }

    private static boolean walking(UUID id) {
        for (Walk w : WALKS) {
            if (w.a.equals(id) || w.b.equals(id)) {
                return true;
            }
        }
        return false;
    }

    static BlockPos bed(Villager v, ServerLevel level) {
        if (!v.getBrain().hasMemoryValue(MemoryModuleType.HOME)) {
            return null;
        }
        Optional<GlobalPos> h = v.getBrain().getMemory(MemoryModuleType.HOME);
        return h.isPresent() && h.get().dimension().equals(level.dimension()) ? h.get().pos() : null;
    }

    private static void walkTo(Villager v, BlockPos to, float speed, int close) {
        v.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(to, speed, close));
    }

    private static String vkey(ServerLevel level, BlockPos bell) {
        return level.dimension().location() + "|" + bell.toShortString();
    }

    private static Item goods(Villager v) {
        VillagerProfession pr = v.getVillagerData().getProfession();
        if (pr == VillagerProfession.FARMER) {
            return Items.BREAD;
        } else if (pr == VillagerProfession.FISHERMAN) {
            return Items.COD;
        } else if (pr == VillagerProfession.BUTCHER) {
            return Items.PORKCHOP;
        } else if (pr == VillagerProfession.SHEPHERD) {
            return Items.WHITE_WOOL;
        } else if (pr == VillagerProfession.LIBRARIAN) {
            return Items.BOOK;
        } else if (pr == VillagerProfession.CLERIC) {
            return Items.REDSTONE;
        } else if (pr == VillagerProfession.ARMORER || pr == VillagerProfession.WEAPONSMITH) {
            return Items.IRON_INGOT;
        } else if (pr == VillagerProfession.TOOLSMITH) {
            return Items.COAL;
        } else if (pr == VillagerProfession.FLETCHER) {
            return Items.ARROW;
        } else if (pr == VillagerProfession.MASON) {
            return Items.BRICK;
        } else if (pr == VillagerProfession.CARTOGRAPHER) {
            return Items.PAPER;
        } else if (pr == VillagerProfession.LEATHERWORKER) {
            return Items.LEATHER;
        }
        return null;
    }

    /** What a villager hands over in a trade between neighbours: their goods, or an emerald (a modded trade, say). */
    private static Item tradeGoods(Villager v) {
        Item g = goods(v);
        return g != null ? g : Items.EMERALD;
    }

    // ---- ticking

    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 20 != 0 || !LifeSettings.get().socialLife) {
            return;
        }
        int t = srv.getTickCount();
        Set<String> bells = new HashSet<>();
        Set<UUID> sheltered = new HashSet<>();
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            long day = level.getDayTime() / 24000L, tod = level.getDayTime() % 24000L;
            if (t % 100 == 40 && tod >= 12500 && tod < 23000) {
                night(level, p, sheltered);
            }
            if (t % 40 == 0 && level.isRaining()) {
                weather(level, p, sheltered, day);
            } else if (!level.isRaining()) {
                SHELTERING.clear(); // the rain's over: out they go
            }
            BlockPos bell = Crimes.bell(level, p.blockPosition(), 64);
            if (bell == null) {
                if (t % 200 == 0) {
                    visit(level, p, day, tod);
                }
                continue;
            }
            String vk = vkey(level, bell);
            if (t % 100 == 0) {
                welcomeBack(level, p, bell, vk, day);
            }
            if (t % 200 == 0) {
                visit(level, p, day, tod);
            }
            if (!bells.add(vk)) {
                continue;
            }
            if (tod >= 5800 && tod < 7200 && !level.isRaining() && !Events.busyToday(level, bell)) {
                meal(level, bell, vk, day, tod);
            }
            if (t % 1200 == 0 && tod > 1000 && tod < 11000 && !level.isRaining() && RNG.nextInt(2) == 0) {
                startTrade(level, bell);
            }
        }
        walks(srv);
        if (DONE.size() > 500) {
            DONE.clear();
        }
    }

    /** Villagers who have gone in out of the rain, and the bed they went to: they stay in until it stops. */
    private static final java.util.Map<UUID, BlockPos> SHELTERING = new java.util.HashMap<>();

    /**
     * Rain: everyone but the guards heads home (kids may stay out playing in light rain), and stays in until it
     * stops: their day would otherwise take them straight back out into it, and the rain send them in again.
     */
    private static void weather(ServerLevel level, ServerPlayer p, Set<UUID> sheltered, long day) {
        boolean storm = level.isThundering();
        for (Villager v : level.getEntitiesOfClass(Villager.class, p.getBoundingBox().inflate(96, 32, 96),
                v -> v.isAlive() && !busy(v))) {
            if (!sheltered.add(v.getUUID())) {
                continue;
            }
            BlockPos in = SHELTERING.get(v.getUUID());
            if (in != null && !level.isRainingAt(v.blockPosition().above())) {
                // in out of the rain: wandering off from home, they're turned back before they reach the door
                if (in.distSqr(v.blockPosition()) > 4 * 4 && in.distSqr(v.blockPosition()) < 64 * 64) {
                    walkTo(v, in, 0.5f, 1);
                }
                continue;
            }
            if (!level.isRainingAt(v.blockPosition().above())) {
                continue;
            }
            if (v.isBaby() && !storm && new Random(v.getUUID().getMostSignificantBits() ^ day).nextBoolean()) {
                if (RNG.nextInt(5) == 0) {
                    level.sendParticles(ParticleTypes.SPLASH, v.getX(), v.getY() + 0.2, v.getZ(), 6, 0.3, 0.1, 0.3, 0.1);
                }
                continue; // playing in the rain
            }
            BlockPos bed = bed(v, level);
            if (bed != null && bed.distSqr(v.blockPosition()) < 64 * 64) {
                walkTo(v, bed, storm ? 0.7f : 0.6f, 1);
                if (!level.isRainingAt(bed.above())) {
                    SHELTERING.put(v.getUUID(), bed); // a roof over it: they keep to it till the rain stops
                }
            }
        }
    }

    /**
     * Night, for villagers with no bed of their own. Vanilla has them look for a roof only right beside them, so one
     * caught out in the square at nightfall stands there till morning, among the monsters. Instead they head in to
     * the nearest house (by its nearest bed, theirs or not) and spend the night indoors, as vanilla then has them.
     */
    private static void night(ServerLevel level, ServerPlayer p, Set<UUID> sheltered) {
        var poi = level.getPoiManager();
        for (Villager v : level.getEntitiesOfClass(Villager.class, p.getBoundingBox().inflate(96, 32, 96),
                v -> v.isAlive() && !busy(v) && !Builds.held(v.getUUID()) && !walking(v.getUUID()))) {
            if (sheltered.contains(v.getUUID()) || bed(v, level) != null || Stuck.helpedLately(level, v.getUUID())
                    || !level.canSeeSky(v.blockPosition().above()) || v.getBrain().hasMemoryValue(MemoryModuleType.WALK_TARGET)
                    && v.getBrain().getMemory(MemoryModuleType.WALK_TARGET).get().getTarget().currentBlockPosition()
                            .distSqr(v.blockPosition()) > 16) {
                continue; // has a bed, already under a roof, already on the way somewhere, or the way just led onto a perch
            }
            var a = v.getBrain().getActiveNonCoreActivity().orElse(null);
            if (a != net.minecraft.world.entity.schedule.Activity.REST) {
                continue;
            }
            poi.findClosest(h -> h.is(net.minecraft.world.entity.ai.village.poi.PoiTypes.HOME), v.blockPosition(), 48,
                    net.minecraft.world.entity.ai.village.poi.PoiManager.Occupancy.ANY)
                    .ifPresent(bedPos -> walkTo(v, bedPos, 0.5f, 2));
        }
    }

    private static void welcomeBack(ServerLevel level, ServerPlayer p, BlockPos bell, String vk, long day) {
        Homes.Home h = Homes.of(p);
        if (h != null && h.dim.equals(level.dimension().location().toString())
                && new BlockPos(h.x, h.y, h.z).distSqr(bell) < 96 * 96) {
            return; // residents get their own welcome home
        }
        String k = p.getUUID() + "|" + vk;
        Long last = LifeState.data.visits.get(k);
        if (last != null && last == day) {
            return;
        }
        LifeState.data.visits.put(k, day);
        LifeState.save();
        if (last == null || day - last < 5) {
            return;
        }
        RETURNED.put(k + "|" + day, day - last);
        Mob greeter = null;
        for (Villager v : level.getEntitiesOfClass(Villager.class, p.getBoundingBox().inflate(16, 6, 16),
                v -> v.isAlive() && !v.isBaby() && !busy(v) && v.hasLineOfSight(p) && Regard.get(v, p) >= 0)) {
            if (greeter == null || v.distanceToSqr(p) < greeter.distanceToSqr(p)) {
                greeter = v;
            }
        }
        if (greeter != null) {
            VillagesRebuiltApi.fire(greeter, p, "welcome_back", String.valueOf(day - last));
        }
    }

    /** Midday: villagers gather at the bell to eat together, and swap opinions while they're at it. */
    private static void meal(ServerLevel level, BlockPos bell, String vk, long day, long tod) {
        List<Villager> folk = level.getEntitiesOfClass(Villager.class, new AABB(bell).inflate(40, 12, 40),
                Membership.mine(level, bell, v -> v.isAlive() && !v.isBaby() && !busy(v) && !walking(v.getUUID()) && !Stuck.helpedLately(level, v.getUUID())));
        List<Villager> at = new ArrayList<>();
        for (Villager v : folk) {
            if (v.blockPosition().distSqr(bell) > 36) {
                int h = v.getUUID().hashCode();
                walkTo(v, bell.offset(Math.floorMod(h, 7) - 3, 0, Math.floorMod(h >> 4, 7) - 3), 0.5f, 1);
                continue;
            }
            at.add(v);
            if (RNG.nextInt(5) == 0) {
                v.swing(InteractionHand.MAIN_HAND);
                ItemStack food = new ItemStack(RNG.nextBoolean() ? Items.BREAD : Items.BAKED_POTATO);
                level.sendParticles(new ItemParticleOption(ParticleTypes.ITEM, food), v.getX(), v.getEyeY() - 0.1,
                        v.getZ(), 4, 0.1, 0.05, 0.1, 0.05);
                v.playSound(SoundEvents.GENERIC_EAT, 0.5f, 1f);
            }
        }
        if (tod >= 6400 && at.size() >= 2 && DONE.add("meal|" + vk + "|" + day)) {
            Collections.shuffle(at, RNG);
            List<ServerPlayer> players = level.getEntitiesOfClass(ServerPlayer.class, new AABB(bell).inflate(160, 64, 160));
            for (int i = 0; i + 1 < at.size(); i += 2) {
                for (ServerPlayer pl : players) {
                    Regard.spread(at.get(i), at.get(i + 1), pl.getUUID());
                }
            }
        }
    }

    private static void startTrade(ServerLevel level, BlockPos bell) {
        List<Villager> folk = level.getEntitiesOfClass(Villager.class, new AABB(bell).inflate(32, 12, 32),
                Membership.mine(level, bell, v -> v.isAlive() && !v.isBaby() && !busy(v) && !walking(v.getUUID()) && goods(v) != null));
        if (folk.size() < 2) {
            return;
        }
        Collections.shuffle(folk, RNG);
        Villager a = folk.get(0);
        for (Villager b : folk) {
            if (b != a && goods(b) != goods(a) && b.distanceToSqr(a) < 24 * 24) {
                Walk w = new Walk();
                w.a = a.getUUID();
                w.b = b.getUUID();
                w.start = level.getGameTime();
                w.kind = "trade";
                WALKS.add(w);
                return;
            }
        }
    }

    /** A friend (regard 40+) drops by while the player is home, once a day at most. */
    private static void visit(ServerLevel level, ServerPlayer p, long day, long tod) {
        Homes.Home h = Homes.of(p);
        if (tod < 1000 || tod > 11000 || h == null || !h.dim.equals(level.dimension().location().toString())
                || level.isRaining()) {
            return;
        }
        BlockPos home = new BlockPos(h.x, h.y, h.z);
        if (p.blockPosition().distSqr(home) > 10 * 10 || DONE.contains("visit|" + p.getUUID() + "|" + day)
                || RNG.nextInt(10) != 0) {
            return;
        }
        Villager best = null;
        for (Villager v : level.getEntitiesOfClass(Villager.class, new AABB(home).inflate(64, 16, 64),
                v -> v.isAlive() && !v.isBaby() && !busy(v) && !walking(v.getUUID()) && Regard.get(v, p) >= 40
                        && v.distanceToSqr(p) > 8 * 8)) {
            if (best == null || Regard.get(v, p) > Regard.get(best, p)) {
                best = v;
            }
        }
        if (best == null) {
            return;
        }
        DONE.add("visit|" + p.getUUID() + "|" + day);
        Walk w = new Walk();
        w.a = best.getUUID();
        w.b = p.getUUID();
        w.start = level.getGameTime();
        w.kind = "visit";
        WALKS.add(w);
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} is dropping by {}'s home", best.getName().getString(), p.getName().getString());
    }

    private static void walks(MinecraftServer srv) {
        Iterator<Walk> it = WALKS.iterator();
        while (it.hasNext()) {
            Walk w = it.next();
            Entity ae = LifeState.find(srv, w.a);
            Entity be = w.kind.equals("visit") ? srv.getPlayerList().getPlayer(w.b) : LifeState.find(srv, w.b);
            if (!(ae instanceof Villager a) || !a.isAlive() || be == null || !be.isAlive() || a.level() != be.level()
                    || !(a.level() instanceof ServerLevel level) || level.getGameTime() - w.start > (w.kind.equals("visit") ? 2400 : 600)
                    || busy(a)) {
                it.remove();
                continue;
            }
            if (a.distanceTo(be) > 2.8) {
                walkTo(a, be.blockPosition(), 0.55f, 1);
                continue;
            }
            it.remove();
            a.getNavigation().stop();
            a.getLookControl().setLookAt(be);
            if (w.kind.equals("visit")) {
                ServerPlayer p = (ServerPlayer) be;
                Regard.adjust(a, p, 1);
                VillagesRebuiltApi.fire(a, p, "house_visit", "");
                continue;
            }
            Villager b = (Villager) be;
            b.getLookControl().setLookAt(a);
            a.swing(InteractionHand.MAIN_HAND);
            b.swing(InteractionHand.MAIN_HAND);
            Item ga = tradeGoods(a), gb = tradeGoods(b);
            level.sendParticles(new ItemParticleOption(ParticleTypes.ITEM, new ItemStack(ga)), b.getX(), b.getEyeY() - 0.2,
                    b.getZ(), 5, 0.15, 0.1, 0.15, 0.03);
            level.sendParticles(new ItemParticleOption(ParticleTypes.ITEM, new ItemStack(gb)), a.getX(), a.getEyeY() - 0.2,
                    a.getZ(), 5, 0.15, 0.1, 0.15, 0.03);
            level.sendParticles(ParticleTypes.HAPPY_VILLAGER, (a.getX() + b.getX()) / 2, a.getEyeY() + 0.3,
                    (a.getZ() + b.getZ()) / 2, 4, 0.4, 0.2, 0.4, 0);
            a.playSound(SoundEvents.VILLAGER_TRADE, 0.8f, 1f);
            BlockPos taxBell = Crimes.bell(level, a.blockPosition(), 96);
            if (taxBell != null) {
                Treasury.add(level, taxBell, LifeSettings.get().treasuryVillagerTrade * Laws.tax(level, taxBell) / 0.1,
                        "villagers' trades", true);
            }
            ServerPlayer near = null;
            for (ServerPlayer pl : level.getEntitiesOfClass(ServerPlayer.class, a.getBoundingBox().inflate(16, 6, 16))) {
                Regard.spread(a, b, pl.getUUID());
                near = pl;
            }
            if (near != null) {
                VillagesRebuiltApi.fire(a, near, "villager_trade", b.getName().getString() + "|"
                        + new ItemStack(ga).getHoverName().getString() + "|" + new ItemStack(gb).getHoverName().getString());
            }
        }
    }

    // ---- for the AI

    static String status(Mob mob, Player p) {
        if (!LifeSettings.get().socialLife || !(mob.level() instanceof ServerLevel level)) {
            return "";
        }
        BlockPos bell = Crimes.bell(level, mob.blockPosition(), 64);
        if (bell == null) {
            return "";
        }
        long day = level.getDayTime() / 24000L, tod = level.getDayTime() % 24000L;
        List<String> out = new ArrayList<>();
        Long away = RETURNED.get(p.getUUID() + "|" + vkey(level, bell) + "|" + day);
        if (away != null) {
            out.add(p.getName().getString() + " is back in the village after " + away + " days away; nobody's seen them"
                    + " in a while.");
        }
        if (mob instanceof Villager && tod >= 5800 && tod < 7200 && !level.isRaining() && !Events.busyToday(level, bell)
                && mob.blockPosition().distSqr(bell) < 64) {
            out.add("It's midday, and you're having lunch with the neighbors at the bell.");
        }
        if (mob instanceof Villager && level.isRainingAt(mob.blockPosition().above())) {
            out.add(level.isThundering() ? "There's a thunderstorm, and you want to get indoors before the monsters"
                    + " come out." : "It's raining, and you'd rather be indoors.");
        }
        return String.join(" ", out);
    }
}
