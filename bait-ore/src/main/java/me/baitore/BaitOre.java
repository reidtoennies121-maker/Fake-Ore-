package me.baitore;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

public class BaitOre extends JavaPlugin implements Listener {
    private static final List<Material> ORES = List.of(
            Material.DIAMOND_ORE, Material.EMERALD_ORE, Material.GOLD_ORE, Material.IRON_ORE,
            Material.LAPIS_ORE, Material.REDSTONE_ORE, Material.COPPER_ORE, Material.COAL_ORE,
            Material.ANCIENT_DEBRIS);
    private static final BlockFace[] SIDES = {BlockFace.UP, BlockFace.DOWN, BlockFace.NORTH,
            BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST};
    private static final int VEIN_SIZE = 4;

    // suspect -> fake blocks only they can see
    private final Map<UUID, Map<Location, BlockData>> baits = new HashMap<>();
    private final Map<UUID, Integer> hits = new HashMap<>();

    private static class Menu implements InventoryHolder {
        final UUID target;
        Inventory inventory;
        Menu(UUID target) { this.target = target; }
        @Override public Inventory getInventory() { return inventory; }
    }

    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::resend, 60L, 60L);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player admin)) return true;
        if (args.length != 1) return false;
        Player target = Bukkit.getPlayerExact(args[0]);
        if (target == null) {
            admin.sendMessage(ChatColor.RED + "That player isn't online.");
            return true;
        }
        Menu menu = new Menu(target.getUniqueId());
        menu.inventory = Bukkit.createInventory(menu, 18, "Bait ore: " + target.getName());
        for (int i = 0; i < ORES.size(); i++) menu.inventory.setItem(i, new ItemStack(ORES.get(i)));
        menu.inventory.setItem(17, new ItemStack(Material.BARRIER)); // clear baits
        admin.openInventory(menu.inventory);
        return true;
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof Menu menu)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player admin)) return;
        if (event.getClickedInventory() != event.getInventory()) return;
        Player target = Bukkit.getPlayer(menu.target);
        if (target == null) return;

        int slot = event.getSlot();
        if (slot == 17) {
            clear(target);
            admin.sendMessage(ChatColor.GREEN + "Cleared baits for " + target.getName());
        } else if (slot < ORES.size()) {
            spawn(admin, target, ORES.get(slot));
        } else return;
        getServer().getScheduler().runTask(this, () -> admin.closeInventory());
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof Menu) event.setCancelled(true);
    }

    private void spawn(Player admin, Player target, Material ore) {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        Location center = target.getLocation();
        for (int attempt = 0; attempt < 4000; attempt++) {
            int x = center.getBlockX() + random.nextInt(-14, 15);
            int y = center.getBlockY() + random.nextInt(-10, 5);
            int z = center.getBlockZ() + random.nextInt(-14, 15);
            World world = center.getWorld();
            if (y <= world.getMinHeight() || y >= world.getMaxHeight() - 1) continue;
            if (!world.isChunkLoaded(x >> 4, z >> 4)) continue;
            Block start = world.getBlockAt(x, y, z);
            if (start.getLocation().distanceSquared(center) < 36 || !hidden(start, ore)) continue;

            List<Block> vein = new ArrayList<>(List.of(start));
            for (BlockFace face : SIDES) {
                Block next = start.getRelative(face);
                if (vein.size() < VEIN_SIZE && hidden(next, ore)) vein.add(next);
            }
            Map<Location, BlockData> mine = baits.computeIfAbsent(target.getUniqueId(), k -> new HashMap<>());
            for (Block block : vein) {
                BlockData fake = fakeFor(block, ore).createBlockData();
                mine.put(block.getLocation(), fake);
                target.sendBlockChange(block.getLocation(), fake);
            }
            admin.sendMessage(ChatColor.GREEN + "Bait placed for " + target.getName() + " at "
                    + x + " " + y + " " + z);
            return;
        }
        admin.sendMessage(ChatColor.RED + "No hidden spot nearby. Try when they're underground.");
    }

    /** A matching stone type, completely surrounded so nobody can see it normally. */
    private boolean hidden(Block block, Material ore) {
        Material type = block.getType();
        boolean host = ore == Material.ANCIENT_DEBRIS
                ? type == Material.NETHERRACK
                : type == Material.STONE || type == Material.DEEPSLATE;
        if (!host) return false;
        for (BlockFace face : SIDES) {
            if (!block.getRelative(face).getType().isOccluding()) return false;
        }
        return true;
    }

    private Material fakeFor(Block block, Material ore) {
        if (block.getType() != Material.DEEPSLATE) return ore;
        return Material.valueOf("DEEPSLATE_" + ore.name());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBreak(BlockBreakEvent event) {
        Player player = event.getPlayer();
        Location location = event.getBlock().getLocation();
        Map<Location, BlockData> mine = baits.get(player.getUniqueId());
        if (mine == null) return;
        BlockData fake = mine.remove(location);
        if (fake == null) return;

        event.setCancelled(true); // nothing drops
        int count = hits.merge(player.getUniqueId(), 1, Integer::sum);
        String alert = ChatColor.RED + "[BaitOre] " + player.getName() + " mined fake "
                + fake.getMaterial().name() + " at " + location.getBlockX() + " "
                + location.getBlockY() + " " + location.getBlockZ() + " (total: " + count + ")";
        for (Player staff : Bukkit.getOnlinePlayers()) {
            if (staff.hasPermission("baitore.use")) staff.sendMessage(alert);
        }
        getLogger().info(ChatColor.stripColor(alert));
    }

    private void resend() {
        baits.forEach((id, mine) -> {
            Player player = Bukkit.getPlayer(id);
            if (player == null) return;
            mine.forEach((location, fake) -> {
                if (location.getWorld().equals(player.getWorld())
                        && location.isChunkLoaded()
                        && location.getBlock().getType().isOccluding()) {
                    player.sendBlockChange(location, fake);
                }
            });
        });
    }

    private void clear(Player target) {
        Map<Location, BlockData> mine = baits.remove(target.getUniqueId());
        if (mine == null) return;
        mine.keySet().forEach(location -> {
            if (location.getWorld().equals(target.getWorld())) {
                target.sendBlockChange(location, location.getBlock().getBlockData());
            }
        });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        baits.remove(event.getPlayer().getUniqueId());
    }
}
