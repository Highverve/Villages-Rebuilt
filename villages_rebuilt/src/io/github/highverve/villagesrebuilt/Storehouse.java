package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * The village storehouse: double chests kept with the village (not in any block), opened only from its bell's
 * Ledger. "supplies" holds blocks for paths (and later palisades, and what deconstruction takes down).
 */
final class Storehouse {
    private Storehouse() {
    }

    static final int SIZE = 54;
    static final String SUPPLIES = "supplies";
    /** What villagers pick up lying about the village; emptied every third midnight. */
    static final String DISPOSAL = "disposal";
    /** What expeditions bring home. */
    static final String EXPEDITIONS = "expeditions";
    /** Swords and armor for the guards (see {@link Armory}). */
    static final String ARMORY = "armory";

    /** One chest, live while the server runs; written back into the state as it changes. */
    static final class Box extends SimpleContainer {
        final String key, dim;
        final BlockPos bell;
        final RegistryAccess reg;

        Box(String key, String dim, BlockPos bell, RegistryAccess reg) {
            super(SIZE);
            this.key = key;
            this.dim = dim;
            this.bell = bell;
            this.reg = reg;
        }

        /** The bell each viewer opened it from. */
        final Map<java.util.UUID, BlockPos> from = new HashMap<>();

        @Override
        public boolean stillValid(Player p) {
            return p.level().dimension().location().toString().equals(dim)
                    && p.blockPosition().distSqr(from.getOrDefault(p.getUUID(), bell)) < 16 * 16;
        }

        @Override
        public void setChanged() {
            super.setChanged();
            List<String> out = new ArrayList<>();
            for (int i = 0; i < getContainerSize(); i++) {
                ItemStack s = getItem(i);
                out.add(s.isEmpty() ? "" : s.save(reg).toString());
            }
            LifeState.data.stores.put(key, out);
        }

        @Override
        public void stopOpen(Player p) {
            super.stopOpen(p);
            LifeState.save();
        }
    }

    private static final Map<String, Box> BOXES = new HashMap<>();

    static void clear() {
        BOXES.clear();
    }

    static Box box(ServerLevel level, BlockPos bell, String kind) {
        String vk = Builds.vkey(level, bell);
        String key = vk + "#" + kind;
        Box b = BOXES.get(key);
        if (b != null) {
            return b;
        }
        b = new Box(key, level.dimension().location().toString(), bell, level.registryAccess());
        List<String> saved = LifeState.data.stores.get(key);
        if (saved != null) {
            for (int i = 0; i < Math.min(SIZE, saved.size()); i++) {
                String s = saved.get(i);
                if (s == null || s.isEmpty()) {
                    continue;
                }
                try {
                    b.setItem(i, ItemStack.parse(level.registryAccess(), TagParser.parseTag(s)).orElse(ItemStack.EMPTY));
                } catch (Exception e) {
                    VillagesRebuilt.LOG.warn("[villages_rebuilt] Could not read a storehouse item: {}", e.toString());
                }
            }
        }
        BOXES.put(key, b);
        if (kind.equals(SUPPLIES)) {
            // blocks supplied for paths before there was a storehouse move in
            Paths.Plan pl = LifeState.data.paths.get(vk);
            if (pl != null && !pl.stock.isEmpty()) {
                Map<String, Integer> left = new HashMap<>();
                for (var en : pl.stock.entrySet()) {
                    int l = put(b, en.getKey(), en.getValue());
                    if (l > 0) {
                        left.put(en.getKey(), l);
                    }
                }
                pl.stock = left;
                LifeState.save();
            }
        }
        return b;
    }

    static void open(ServerPlayer p, ServerLevel level, BlockPos bell, String kind, String title) {
        Hoard.stock(level, bell, kind); // a world village's stores fill on first look
        Box b = box(level, bell, kind);
        b.from.put(p.getUUID(), Ledger.ringOf(p, bell));
        p.openMenu(new SimpleMenuProvider((id, inv, pl) -> ChestMenu.sixRows(id, inv, b), Component.literal(title)));
    }

    private static Item item(String id) {
        ResourceLocation rl = ResourceLocation.tryParse(id);
        return rl == null ? null : BuiltInRegistries.ITEM.getOptional(rl).orElse(null);
    }

    /** A plain stack of this item (nothing named or enchanted: those are someone's, not building stock). */
    private static boolean plain(ItemStack s, Item item) {
        return !s.isEmpty() && s.is(item) && s.getComponentsPatch().isEmpty();
    }

    static int count(ServerLevel level, BlockPos bell, String id) {
        Item item = item(id);
        if (item == null) {
            return 0;
        }
        Box b = box(level, bell, SUPPLIES);
        int n = 0;
        for (int i = 0; i < b.getContainerSize(); i++) {
            if (plain(b.getItem(i), item)) {
                n += b.getItem(i).getCount();
            }
        }
        return n;
    }

    /** Takes up to n; returns how many it took. */
    static int take(ServerLevel level, BlockPos bell, String id, int n) {
        Item item = item(id);
        if (item == null) {
            return 0;
        }
        Box b = box(level, bell, SUPPLIES);
        int took = 0;
        for (int i = b.getContainerSize() - 1; i >= 0 && took < n; i--) {
            ItemStack s = b.getItem(i);
            if (plain(s, item)) {
                int k = Math.min(n - took, s.getCount());
                s.shrink(k);
                took += k;
            }
        }
        if (took > 0) {
            b.setChanged();
        }
        return took;
    }

    /** Puts n in; returns how many didn't fit. */
    static int put(ServerLevel level, BlockPos bell, String id, int n) {
        return put(box(level, bell, SUPPLIES), id, n);
    }

    private static int put(Box b, String id, int n) {
        Item item = item(id);
        if (item == null || n <= 0) {
            return Math.max(0, n);
        }
        while (n > 0) {
            int k = Math.min(n, item.getDefaultMaxStackSize());
            ItemStack rest = b.addItem(new ItemStack(item, k));
            n -= k - rest.getCount();
            if (!rest.isEmpty()) {
                break;
            }
        }
        b.setChanged();
        return n;
    }

    /** What's in the supplies chest (plain stacks), item id -> count, biggest first. */
    static Map<String, Integer> contents(ServerLevel level, BlockPos bell) {
        Box b = box(level, bell, SUPPLIES);
        Map<String, Integer> m = new HashMap<>();
        for (int i = 0; i < b.getContainerSize(); i++) {
            ItemStack s = b.getItem(i);
            if (!s.isEmpty() && s.getComponentsPatch().isEmpty()) {
                m.merge(BuiltInRegistries.ITEM.getKey(s.getItem()).toString(), s.getCount(), Integer::sum);
            }
        }
        Map<String, Integer> sorted = new LinkedHashMap<>();
        m.entrySet().stream().sorted((x, y) -> y.getValue() - x.getValue()).forEach(e -> sorted.put(e.getKey(), e.getValue()));
        return sorted;
    }

    /** Throws out everything in a chest (by its key). */
    static void empty(String key) {
        Box b = BOXES.get(key);
        if (b != null) {
            b.clearContent();
        }
        LifeState.data.stores.remove(key);
        LifeState.save();
    }

    static int slotsUsed(ServerLevel level, BlockPos bell, String kind) {
        Box b = box(level, bell, kind);
        int n = 0;
        for (int i = 0; i < b.getContainerSize(); i++) {
            if (!b.getItem(i).isEmpty()) {
                n++;
            }
        }
        return n;
    }
}
