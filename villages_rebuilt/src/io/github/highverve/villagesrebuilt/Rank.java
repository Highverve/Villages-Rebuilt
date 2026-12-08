package io.github.highverve.villagesrebuilt;

import java.util.Map;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;

/**
 * A player's rank in a village: Stranger, Resident (their home is here), Advisor and Elder. Advisor and Elder are
 * earned by Standing and kept on record, with room either side so a bad day doesn't undo them: Advisor at over 50,
 * lost under 25; Elder at over 90, lost under 60. A village has one Elder: a player who becomes it takes over from
 * the villager elder (who steps aside, and takes the role back if the player loses it). A village's founder is always
 * at least an Advisor.
 */
final class Rank {
    private Rank() {
    }

    static final int STRANGER = 0, RESIDENT = 1, ADVISOR = 2, ELDER = 3;
    private static final String[] NAMES = {"Stranger", "Resident", "Advisor", "Elder"};

    static String name(int rank) {
        return NAMES[Math.max(0, Math.min(3, rank))];
    }

    private static Map<String, Integer> all() {
        return LifeState.data.ranks;
    }

    private static String vk(ServerLevel level, BlockPos bell) {
        return Builds.vkey(level, Crimes.main(level, bell));
    }

    private static String key(ServerLevel level, BlockPos bell, Player p) {
        return p.getUUID() + "|" + vk(level, bell);
    }

    private static boolean founder(ServerLevel level, BlockPos bell, Player p) {
        Settlements.Settlement s = Settlements.ofBell(level, Crimes.main(level, bell));
        return Settlements.founderOf(s, p);
    }

    private static boolean resident(ServerLevel level, BlockPos bell, Player p) {
        Homes.Home h = Homes.of(p);
        return h != null && h.dim.equals(level.dimension().location().toString())
                && bell.distSqr(new BlockPos(h.x, h.y, h.z)) < 96 * 96;
    }

    /** The player's rank here: Advisor and Elder from the record, Resident from where their home is. */
    static int of(ServerLevel level, BlockPos bell, Player p) {
        int r = all().getOrDefault(key(level, bell, p), STRANGER);
        if (r < ADVISOR && founder(level, bell, p)) {
            r = ADVISOR;
        }
        if (r < RESIDENT && resident(level, bell, p)) {
            r = RESIDENT;
        }
        return r;
    }

    static boolean atLeast(ServerLevel level, BlockPos bell, Player p, int rank) {
        return of(level, bell, p) >= rank;
    }

    /** The player who is this village's Elder (their UUID), or null while a villager is. */
    static String elderPlayer(ServerLevel level, BlockPos bell) {
        String tail = "|" + vk(level, bell);
        for (var en : all().entrySet()) {
            if (en.getValue() == ELDER && en.getKey().endsWith(tail)) {
                return en.getKey().substring(0, en.getKey().length() - tail.length());
            }
        }
        return null;
    }

    /** Who speaks for the village: the player Elder's name, or the villager elder's. */
    static String elderName(ServerLevel level, BlockPos bell) {
        String id = elderPlayer(level, bell);
        if (id != null) {
            try {
                ServerPlayer p = level.getServer().getPlayerList().getPlayer(java.util.UUID.fromString(id));
                if (p != null) {
                    return p.getName().getString();
                }
                var prof = level.getServer().getProfileCache();
                if (prof != null) {
                    var gp = prof.get(java.util.UUID.fromString(id));
                    if (gp.isPresent()) {
                        return gp.get().getName();
                    }
                }
            } catch (IllegalArgumentException ignored) {
            }
            return "a player";
        }
        return Elder.elderName(level, Crimes.main(level, bell));
    }

    /** Voted down a rank: Elder to Advisor, Advisor to none; they can't rise again here for three days. */
    static void demote(ServerLevel level, BlockPos bell, String id) {
        String key = id + "|" + vk(level, bell);
        int was = all().getOrDefault(key, STRANGER);
        int now = was == ELDER ? ADVISOR : STRANGER;
        all().put(key, now);
        LifeState.data.rankHold.put(key, level.getDayTime() / 24000L + 3);
        LifeState.save();
        try {
            ServerPlayer p = level.getServer().getPlayerList().getPlayer(java.util.UUID.fromString(id));
            if (p != null) {
                tell(level, bell, p, "The village voted to " + (was == ELDER ? "take the Eldership from you." : "strip you"
                        + " of your place as Advisor."), ChatFormatting.RED);
            }
        } catch (IllegalArgumentException ignored) {
        }
    }

    /** Testing: sets the player's rank here outright (no waiting period; another player Elder becomes Advisor). */
    static void set(ServerLevel level, BlockPos bell, Player p, int rank) {
        String id = p.getUUID().toString(), tail = "|" + vk(level, bell);
        if (rank >= ELDER) {
            String old = elderPlayer(level, bell);
            if (old != null && !old.equals(id)) {
                all().put(old + tail, ADVISOR);
            }
        }
        all().put(id + tail, Math.max(STRANGER, Math.min(ELDER, rank)));
        LifeState.data.rankHold.remove(id + tail);
        LifeState.save();
    }

    /** Voted in as Elder (a player Elder before them steps down to Advisor). */
    static void elect(ServerLevel level, BlockPos bell, String id, String name) {
        String old = elderPlayer(level, bell);
        String tail = "|" + vk(level, bell);
        if (old != null && !old.equals(id)) {
            all().put(old + tail, ADVISOR);
        }
        all().put(id + tail, ELDER);
        LifeState.data.rankHold.put(id + tail, level.getDayTime() / 24000L + 3); // three days to prove themselves
        LifeState.save();
        Treasury.note(level, bell, name + " was elected Elder");
        try {
            ServerPlayer p = level.getServer().getPlayerList().getPlayer(java.util.UUID.fromString(id));
            if (p != null) {
                tell(level, bell, p, "**The village voted you its " + Msg.g("Elder") + ".**", ChatFormatting.GOLD);
            }
        } catch (IllegalArgumentException ignored) {
        }
    }

    private static void tell(ServerLevel level, BlockPos bell, ServerPlayer p, String msg, ChatFormatting c) {
        // GOLD means an ordinary message: white with its markup; other colours stay whole-message colours
        p.sendSystemMessage(c == ChatFormatting.GOLD ? Msg.of(msg) : Component.literal(msg).withStyle(c));
    }

    /** Every five seconds: each player in a village goes up or down as their Standing there has moved. */
    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 100 != 61) {
            return;
        }
        LifeSettings cfg = LifeSettings.get();
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            if (p.isSpectator()) {
                continue;
            }
            ServerLevel level = p.serverLevel();
            BlockPos near = Crimes.bell(level, p.blockPosition(), 64);
            if (near == null) {
                continue;
            }
            BlockPos bell = Crimes.main(level, near);
            if (Crimes.folk(level, bell).isEmpty()) {
                continue; // nobody about the bell to think anything of anyone (asleep far off, or the village is lost)
            }
            String key = key(level, bell, p);
            int was = all().getOrDefault(key, -1);
            int regard = Crimes.villageRegard(level, bell, p);
            String place = Standing.placeName(level, bell);
            if (was < 0) {
                // first look since ranks were kept: an Advisor by the old reckoning stays one
                boolean old = LifeState.data.rewards.containsKey(p.getUUID() + "|" + level.dimension().location() + "|"
                        + bell.getX() + "," + bell.getY() + "," + bell.getZ()) && regard >= cfg.advisorLose;
                was = old || regard > cfg.advisorGain ? ADVISOR : STRANGER;
                all().put(key, was);
                LifeState.save();
                continue;
            }
            if (p.isCreative()) {
                continue; // a rank set by hand in creative stays put, whatever the standing says
            }
            int now = was;
            Long hold = LifeState.data.rankHold.get(key);
            boolean held = hold != null && level.getDayTime() / 24000L < hold;
            if (was == ELDER && regard < cfg.elderLose && !held) {
                now = ADVISOR;
            } else if (!held && was == ADVISOR && regard > cfg.elderGain && elderPlayer(level, bell) == null) {
                now = ELDER;
            } else if (was == ADVISOR && regard < cfg.advisorLose) {
                now = STRANGER;
            } else if (!held && was < ADVISOR && regard > cfg.advisorGain) {
                now = ADVISOR;
            }
            if (now == was) {
                continue;
            }
            all().put(key, now);
            LifeState.save();
            String old = Elder.elderName(level, bell);
            if (now == ELDER) {
                tell(level, bell, p, "**The villagers of " + Msg.g(place) + " have made you their " + Msg.g("Elder") + ".**"
                        + (old != null ? " " + old + " steps aside, glad of the rest." : ""), ChatFormatting.GOLD);
                Treasury.note(level, bell, p.getName().getString() + " became the Elder");
                for (ServerPlayer o : level.getEntitiesOfClass(ServerPlayer.class, new AABB(bell).inflate(160, 64, 160))) {
                    if (o != p) {
                        tell(level, bell, o, Msg.g(p.getName().getString()) + " is now the " + Msg.g("Elder") + " of "
                                + Msg.g(place) + ".",
                                ChatFormatting.GOLD);
                    }
                }
            } else if (was == ELDER) {
                tell(level, bell, p, "You're no longer the Elder of " + place + "." + (old != null ? " " + old
                        + " takes the role back." : ""), ChatFormatting.RED);
                Treasury.note(level, bell, p.getName().getString() + " stepped down as Elder");
            } else if (now == ADVISOR) {
                tell(level, bell, p, "You're now an " + Msg.g("Advisor") + " of " + Msg.g(place) + ".", ChatFormatting.GOLD);
                Treasury.note(level, bell, p.getName().getString() + " became an Advisor");
            } else {
                tell(level, bell, p, "You're no longer an Advisor of " + place + ".", ChatFormatting.RED);
                Treasury.note(level, bell, p.getName().getString() + " is no longer an Advisor");
            }
            Mob elder = Elder.elder(level, bell);
            if (elder != null && now > was) {
                VillagesRebuiltApi.fire(elder, p, "rank_up", name(now));
            }
        }
    }
}
