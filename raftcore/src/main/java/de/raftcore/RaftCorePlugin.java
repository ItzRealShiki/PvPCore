package de.raftcore;

import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

public final class RaftCorePlugin extends JavaPlugin implements Listener, CommandExecutor, TabCompleter {
    private static final String PREFIX = ChatColor.DARK_PURPLE + "[RaftCore] " + ChatColor.GRAY;
    private static final String MANAGE_TITLE = ChatColor.DARK_PURPLE + "RaftCore Management";

    private YamlConfiguration balances;
    private YamlConfiguration guilds;
    private YamlConfiguration bounties;
    private YamlConfiguration resetState;

    private final Map<UUID, String> guildInvites = new HashMap<>();
    private final Map<UUID, UUID> duelRequests = new HashMap<>();
    private final Map<String, String> guildDuelRequests = new HashMap<>();
    private final Map<UUID, DungeonRun> dungeonByPlayer = new HashMap<>();
    private final Map<UUID, Location> pendingRespawnReturns = new HashMap<>();
    private final Map<UUID, Snapshot> pendingRestores = new HashMap<>();
    private final Map<UUID, DuelMatch> matchByPlayer = new HashMap<>();
    private int dungeonArenaIndex = 0;
    private int duelArenaIndex = 0;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        balances = loadYaml("balances.yml");
        guilds = loadYaml("guilds.yml");
        bounties = loadYaml("bounties.yml");
        resetState = loadYaml("reset-state.yml");

        for (String name : List.of("bal", "rubies", "pay", "payrubies", "eco", "worth",
                "guild", "dungeon", "bounty", "duel", "gduel", "manage")) {
            PluginCommand command = getCommand(name);
            if (command != null) {
                command.setExecutor(this);
                command.setTabCompleter(this);
            } else {
                getLogger().warning("Command /" + name + " is missing from plugin.yml");
            }
        }

        getServer().getPluginManager().registerEvents(this, this);
        getLogger().info("RaftCore enabled. All data is stored independently in the RaftCore folder.");
    }

    @Override
    public void onDisable() {
        saveAll();
    }

    private YamlConfiguration loadYaml(String name) {
        File file = new File(getDataFolder(), name);
        if (!file.exists()) {
            try {
                if (!getDataFolder().exists() && !getDataFolder().mkdirs()) {
                    getLogger().warning("Could not create plugin data folder.");
                }
                if (!file.createNewFile()) getLogger().warning("Could not create " + name);
            } catch (IOException exception) {
                getLogger().severe("Could not create " + name + ": " + exception.getMessage());
            }
        }
        return YamlConfiguration.loadConfiguration(file);
    }

    private void saveYaml(YamlConfiguration yaml, String name) {
        try {
            yaml.save(new File(getDataFolder(), name));
        } catch (IOException exception) {
            getLogger().severe("Could not save " + name + ": " + exception.getMessage());
        }
    }

    private void saveAll() {
        saveYaml(balances, "balances.yml");
        saveYaml(guilds, "guilds.yml");
        saveYaml(bounties, "bounties.yml");
        saveYaml(resetState, "reset-state.yml");
    }

    private void msg(CommandSender sender, String message) {
        sender.sendMessage(PREFIX + message);
    }

    private boolean member(CommandSender sender) {
        if (sender.hasPermission("Owner.Raft") || sender.hasPermission("Admin.Raft")
                || sender.hasPermission("Member.Raft")) return true;
        msg(sender, "You do not have permission to use this command.");
        return false;
    }

    private boolean admin(CommandSender sender) {
        if (sender.hasPermission("Owner.Raft") || sender.hasPermission("Admin.Raft")) return true;
        msg(sender, "You need the Admin.Raft permission.");
        return false;
    }

    private Player requirePlayer(CommandSender sender) {
        if (sender instanceof Player player) return player;
        msg(sender, "This command can only be used by a player.");
        return null;
    }

    private Player onlinePlayer(String name) {
        return Bukkit.getPlayerExact(name);
    }

    private String money(double amount) {
        return String.format(Locale.US, "%,.2f", amount);
    }

    private boolean validAmount(String raw) {
        try {
            double amount = Double.parseDouble(raw);
            return Double.isFinite(amount) && amount > 0 && amount <= 1_000_000_000_000d;
        } catch (NumberFormatException exception) {
            return false;
        }
    }

    private double amount(String raw) {
        return Math.round(Double.parseDouble(raw) * 100.0) / 100.0;
    }

    private double balance(UUID uuid, String currency) {
        return balances.getDouble(uuid + "." + currency, 0.0);
    }

    private void setBalance(UUID uuid, String currency, double value) {
        balances.set(uuid + "." + currency, Math.max(0, Math.round(value * 100.0) / 100.0));
        saveYaml(balances, "balances.yml");
    }

    private boolean takeBalance(UUID uuid, String currency, double value) {
        double current = balance(uuid, currency);
        if (current + 0.00001 < value) return false;
        setBalance(uuid, currency, current - value);
        return true;
    }

    private void addBalance(UUID uuid, String currency, double value) {
        setBalance(uuid, currency, balance(uuid, currency) + value);
    }

    private String currencyName(String currency) {
        return currency.equalsIgnoreCase("rubies") ? "Rubies" : "Money";
    }

    private boolean validCurrency(String currency) {
        return currency.equalsIgnoreCase("money") || currency.equalsIgnoreCase("rubies")
                || currency.equalsIgnoreCase("ruby");
    }

    private String normalizeCurrency(String currency) {
        return currency.equalsIgnoreCase("ruby") ? "rubies" : currency.toLowerCase(Locale.ROOT);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!member(sender) && !command.getName().equalsIgnoreCase("manage")) return true;
        switch (command.getName().toLowerCase(Locale.ROOT)) {
            case "bal" -> commandBalance(sender, args, false);
            case "rubies" -> commandBalance(sender, args, true);
            case "pay" -> commandPay(sender, args, "money");
            case "payrubies" -> commandPay(sender, args, "rubies");
            case "eco" -> commandEco(sender, args);
            case "worth" -> commandWorth(sender, args);
            case "guild" -> commandGuild(sender, args);
            case "dungeon" -> commandDungeon(sender, args);
            case "bounty" -> commandBounty(sender, args);
            case "duel" -> commandDuel(sender, args);
            case "gduel" -> commandGuildDuel(sender, args);
            case "manage" -> commandManage(sender, args);
            default -> msg(sender, "Unknown command.");
        }
        return true;
    }

    private void commandBalance(CommandSender sender, String[] args, boolean rubiesOnly) {
        Player target;
        if (args.length > 0) {
            if (!admin(sender)) return;
            target = onlinePlayer(args[0]);
            if (target == null) {
                msg(sender, "That player is not online.");
                return;
            }
        } else {
            target = requirePlayer(sender);
            if (target == null) return;
        }
        if (rubiesOnly) {
            msg(sender, target.getName() + " has " + money(balance(target.getUniqueId(), "rubies")) + " Rubies.");
        } else {
            msg(sender, target.getName() + "'s balance: " + money(balance(target.getUniqueId(), "money"))
                    + " Money | " + money(balance(target.getUniqueId(), "rubies")) + " Rubies.");
        }
    }

    private void commandPay(CommandSender sender, String[] args, String currency) {
        Player player = requirePlayer(sender);
        if (player == null) return;
        if (args.length != 2 || !validAmount(args[1])) {
            msg(sender, "Usage: /" + (currency.equals("money") ? "pay" : "payrubies") + " <player> <amount>");
            return;
        }
        Player target = onlinePlayer(args[0]);
        if (target == null || target.equals(player)) {
            msg(sender, "Choose another online player.");
            return;
        }
        double value = amount(args[1]);
        if (!takeBalance(player.getUniqueId(), currency, value)) {
            msg(sender, "You do not have enough " + currencyName(currency) + ".");
            return;
        }
        addBalance(target.getUniqueId(), currency, value);
        msg(player, "You sent " + money(value) + " " + currencyName(currency) + " to " + target.getName() + ".");
        msg(target, "You received " + money(value) + " " + currencyName(currency) + " from " + player.getName() + ".");
    }

    private void commandEco(CommandSender sender, String[] args) {
        if (!admin(sender)) return;
        if (args.length != 4 || !validCurrency(args[0])
                || !(args[1].equalsIgnoreCase("give") || args[1].equalsIgnoreCase("take")
                || args[1].equalsIgnoreCase("set")) || !validAmount(args[3])) {
            msg(sender, "Usage: /eco <money|rubies> <give|take|set> <player> <amount>");
            return;
        }
        OfflinePlayer target = Bukkit.getOfflinePlayer(args[2]);
        String currency = normalizeCurrency(args[0]);
        double value = amount(args[3]);
        if (args[1].equalsIgnoreCase("give")) addBalance(target.getUniqueId(), currency, value);
        else if (args[1].equalsIgnoreCase("set")) setBalance(target.getUniqueId(), currency, value);
        else if (!takeBalance(target.getUniqueId(), currency, value)) {
            msg(sender, "That player does not have enough " + currencyName(currency) + ".");
            return;
        }
        msg(sender, "Updated " + target.getName() + "'s " + currencyName(currency) + " balance.");
    }

    private void commandWorth(CommandSender sender, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) return;
        Material material;
        if (args.length == 0) {
            ItemStack hand = player.getInventory().getItemInMainHand();
            if (hand.getType().isAir()) {
                msg(sender, "Hold an item or use /worth <material>.");
                return;
            }
            material = hand.getType();
        } else {
            material = Material.matchMaterial(args[0]);
            if (material == null) {
                msg(sender, "Unknown material: " + args[0]);
                return;
            }
        }
        double unit = getConfig().getDouble("worth.prices." + material.name(), 0.0);
        if (unit <= 0) {
            msg(sender, material.name() + " has no configured sell value.");
            return;
        }
        int stack = args.length == 0 ? player.getInventory().getItemInMainHand().getAmount() : 1;
        msg(sender, material.name() + " is worth " + money(unit) + " Money each. Stack total: "
                + money(unit * stack) + " Money.");
    }

    private String guildPath(UUID playerId) {
        for (String key : guilds.getKeys(false)) {
            if (guilds.getStringList(key + ".members").contains(playerId.toString())) return key;
        }
        return null;
    }

    private String guildName(String key) {
        return key == null ? null : guilds.getString(key + ".name", key);
    }

    private boolean guildLeaderOrAdmin(Player player, String key) {
        return player.hasPermission("Owner.Raft") || player.hasPermission("Admin.Raft")
                || player.getUniqueId().toString().equals(guilds.getString(key + ".leader"));
    }

    private void commandGuild(CommandSender sender, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) return;
        if (args.length == 0) {
            msg(player, "Guild commands: create, invite, accept, leave, info, list, kick, deposit, withdraw, dungeon.");
            return;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        String current = guildPath(player.getUniqueId());

        if (sub.equals("create")) {
            if (args.length != 2 || !args[1].matches("[A-Za-z0-9_]{3,16}")) {
                msg(player, "Usage: /guild create <name> (3-16 letters, numbers or underscores).");
                return;
            }
            if (current != null) {
                msg(player, "You are already in a guild.");
                return;
            }
            String key = args[1].toLowerCase(Locale.ROOT);
            if (guilds.contains(key)) {
                msg(player, "That guild name is already in use.");
                return;
            }
            double cost = getConfig().getDouble("guilds.create-cost", 5000);
            if (!takeBalance(player.getUniqueId(), "money", cost)) {
                msg(player, "Creating a guild costs " + money(cost) + " Money.");
                return;
            }
            guilds.set(key + ".name", args[1]);
            guilds.set(key + ".leader", player.getUniqueId().toString());
            guilds.set(key + ".members", List.of(player.getUniqueId().toString()));
            guilds.set(key + ".bank.money", 0.0);
            guilds.set(key + ".bank.rubies", 0.0);
            guilds.set(key + ".level", 1);
            guilds.set(key + ".experience", 0);
            saveYaml(guilds, "guilds.yml");
            msg(player, "Guild " + args[1] + " created.");
            return;
        }

        if (sub.equals("accept")) {
            String invited = guildInvites.remove(player.getUniqueId());
            if (invited == null) {
                msg(player, "You do not have a pending guild invitation.");
                return;
            }
            if (current != null) {
                msg(player, "Leave your current guild first.");
                return;
            }
            List<String> members = guilds.getStringList(invited + ".members");
            int max = getConfig().getInt("guilds.max-members", 20);
            if (members.size() >= max) {
                msg(player, "That guild is full.");
                return;
            }
            members.add(player.getUniqueId().toString());
            guilds.set(invited + ".members", members);
            saveYaml(guilds, "guilds.yml");
            msg(player, "You joined " + guildName(invited) + ".");
            return;
        }

        if (sub.equals("leave")) {
            if (current == null) {
                msg(player, "You are not in a guild.");
                return;
            }
            if (guildLeaderOrAdmin(player, current)) {
                msg(player, "The guild leader cannot leave. Transfer leadership or disband the guild.");
                return;
            }
            List<String> members = guilds.getStringList(current + ".members");
            members.remove(player.getUniqueId().toString());
            guilds.set(current + ".members", members);
            saveYaml(guilds, "guilds.yml");
            msg(player, "You left " + guildName(current) + ".");
            return;
        }

        if (sub.equals("info")) {
            if (current == null) {
                msg(player, "You are not in a guild.");
                return;
            }
            msg(player, guildName(current) + " | Members: " + guilds.getStringList(current + ".members").size()
                    + " | Level: " + guilds.getInt(current + ".level", 1)
                    + " | Bank: " + money(guilds.getDouble(current + ".bank.money")) + " Money, "
                    + money(guilds.getDouble(current + ".bank.rubies")) + " Rubies.");
            return;
        }

        if (sub.equals("list")) {
            if (guilds.getKeys(false).isEmpty()) {
                msg(player, "No guilds have been created yet.");
                return;
            }
            msg(player, "Guilds: " + String.join(", ", guilds.getKeys(false).stream().map(this::guildName).toList()));
            return;
        }

        if (sub.equals("invite")) {
            if (current == null || !guildLeaderOrAdmin(player, current)) {
                msg(player, "Only your guild leader or an admin can invite players.");
                return;
            }
            if (args.length != 2) {
                msg(player, "Usage: /guild invite <player>");
                return;
            }
            Player target = onlinePlayer(args[1]);
            if (target == null || guildPath(target.getUniqueId()) != null) {
                msg(player, "That player is offline or already belongs to a guild.");
                return;
            }
            guildInvites.put(target.getUniqueId(), current);
            msg(player, "Invitation sent to " + target.getName() + ".");
            msg(target, "You were invited to " + guildName(current) + ". Use /guild accept.");
            return;
        }

        if (sub.equals("kick")) {
            if (current == null || !guildLeaderOrAdmin(player, current) || args.length != 2) {
                msg(player, "Usage: /guild kick <player> (leader or admin only).");
                return;
            }
            Player target = onlinePlayer(args[1]);
            if (target == null || target.getUniqueId().toString().equals(guilds.getString(current + ".leader"))) {
                msg(player, "That player cannot be removed.");
                return;
            }
            List<String> members = guilds.getStringList(current + ".members");
            if (!members.remove(target.getUniqueId().toString())) {
                msg(player, "That player is not in your guild.");
                return;
            }
            guilds.set(current + ".members", members);
            saveYaml(guilds, "guilds.yml");
            msg(target, "You were removed from " + guildName(current) + ".");
            msg(player, "Player removed from your guild.");
            return;
        }

        if (sub.equals("deposit") || sub.equals("withdraw")) {
            if (current == null || args.length != 3 || !validCurrency(args[1]) || !validAmount(args[2])) {
                msg(player, "Usage: /guild " + sub + " <money|rubies> <amount>");
                return;
            }
            String currency = normalizeCurrency(args[1]);
            double value = amount(args[2]);
            String bankPath = current + ".bank." + currency;
            if (sub.equals("deposit")) {
                if (!takeBalance(player.getUniqueId(), currency, value)) {
                    msg(player, "You do not have enough " + currencyName(currency) + ".");
                    return;
                }
                guilds.set(bankPath, guilds.getDouble(bankPath) + value);
            } else {
                if (!guildLeaderOrAdmin(player, current)) {
                    msg(player, "Only the guild leader or an admin can withdraw from the bank.");
                    return;
                }
                double bank = guilds.getDouble(bankPath);
                if (bank < value) {
                    msg(player, "The guild bank does not have enough " + currencyName(currency) + ".");
                    return;
                }
                guilds.set(bankPath, bank - value);
                addBalance(player.getUniqueId(), currency, value);
            }
            saveYaml(guilds, "guilds.yml");
            msg(player, "Guild bank updated. New balance: " + money(guilds.getDouble(bankPath)) + " "
                    + currencyName(currency) + ".");
            return;
        }

        if (sub.equals("dungeon")) {
            if (current == null || !guildLeaderOrAdmin(player, current) || args.length != 2) {
                msg(player, "Usage: /guild dungeon <easy|normal|hard> (leader or admin only).");
                return;
            }
            List<Player> party = new ArrayList<>();
            for (String id : guilds.getStringList(current + ".members")) {
                Player online = Bukkit.getPlayer(UUID.fromString(id));
                if (online != null) party.add(online);
            }
            startDungeon(party, args[1], current);
            return;
        }
        msg(player, "Unknown guild subcommand. Use /guild for the command list.");
    }

    private void commandDungeon(CommandSender sender, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) return;
        if (args.length != 1) {
            msg(player, "Usage: /dungeon <easy|normal|hard>.");
            return;
        }
        startDungeon(List.of(player), args[0], null);
    }

    private void startDungeon(List<Player> party, String difficultyInput, String guildKey) {
        if (party.isEmpty()) return;
        String difficulty = difficultyInput.toLowerCase(Locale.ROOT);
        int level = switch (difficulty) {
            case "easy" -> 1;
            case "normal" -> 2;
            case "hard" -> 3;
            default -> 0;
        };
        if (level == 0) {
            msg(party.getFirst(), "Difficulty must be easy, normal or hard.");
            return;
        }
        for (Player player : party) {
            if (dungeonByPlayer.containsKey(player.getUniqueId()) || matchByPlayer.containsKey(player.getUniqueId())) {
                msg(player, "You are already in an active activity.");
                return;
            }
        }

        World world = getOrCreateWorld("raft_dungeons");
        int arenaX = (dungeonArenaIndex++ * 80) + 10;
        int y = 80;
        buildPlatform(world, arenaX, 0, y, Material.DEEPSLATE_BRICKS);
        Location center = new Location(world, arenaX + 0.5, y + 1, 0.5);
        DungeonRun run = new DungeonRun(center, level, difficulty, guildKey);
        for (Player player : party) {
            run.participants.add(player.getUniqueId());
            run.returns.put(player.getUniqueId(), player.getLocation().clone());
            dungeonByPlayer.put(player.getUniqueId(), run);
            player.teleport(center);
            player.sendMessage(PREFIX + "Dungeon started: " + difficulty.toUpperCase(Locale.ROOT) + ". Clear 3 waves.");
        }
        spawnDungeonWave(run);
    }

    private void spawnDungeonWave(DungeonRun run) {
        if (run.finished) return;
        if (run.wave >= 3) {
            completeDungeon(run);
            return;
        }
        run.wave++;
        World world = run.center.getWorld();
        int count = 2 + run.difficulty * 2 + run.wave;
        for (int i = 0; i < count; i++) {
            double angle = (Math.PI * 2 * i) / Math.max(1, count);
            Location spawn = run.center.clone().add(Math.cos(angle) * 5, 0, Math.sin(angle) * 5);
            EntityType type;
            if (run.wave == 3 && i == 0) type = EntityType.ZOMBIE;
            else type = switch ((i + run.wave) % 3) {
                case 0 -> EntityType.ZOMBIE;
                case 1 -> EntityType.SKELETON;
                default -> EntityType.SPIDER;
            };
            Entity entity = world.spawnEntity(spawn, type);
            entity.setCustomName(ChatColor.RED + (run.wave == 3 && i == 0 ? "Dungeon Guardian" : "Dungeon Raider"));
            entity.setCustomNameVisible(true);
            run.mobs.add(entity.getUniqueId());
        }
        for (UUID id : run.participants) {
            Player player = Bukkit.getPlayer(id);
            if (player != null) msg(player, "Wave " + run.wave + "/3 started. Enemies: " + count + ".");
        }
    }

    private void completeDungeon(DungeonRun run) {
        if (run.finished) return;
        run.finished = true;
        double moneyReward = getConfig().getDouble("dungeons.rewards." + run.difficultyName + ".money", 250.0 * run.difficulty);
        double rubyReward = getConfig().getDouble("dungeons.rewards." + run.difficultyName + ".rubies", 10.0 * run.difficulty);
        for (UUID id : run.participants) {
            Player player = Bukkit.getPlayer(id);
            if (player != null) {
                addBalance(id, "money", moneyReward);
                addBalance(id, "rubies", rubyReward);
                msg(player, "Dungeon cleared! Reward: " + money(moneyReward) + " Money and " + money(rubyReward) + " Rubies.");
            }
            if (run.guildKey != null) {
                guilds.set(run.guildKey + ".bank.money", guilds.getDouble(run.guildKey + ".bank.money") + moneyReward * 0.25);
                guilds.set(run.guildKey + ".experience", guilds.getInt(run.guildKey + ".experience") + 25 * run.difficulty);
            }
        }
        if (run.guildKey != null) {
            int xp = guilds.getInt(run.guildKey + ".experience");
            int level = guilds.getInt(run.guildKey + ".level", 1);
            if (xp >= level * 100) {
                guilds.set(run.guildKey + ".experience", xp - level * 100);
                guilds.set(run.guildKey + ".level", level + 1);
                for (UUID id : run.participants) {
                    Player player = Bukkit.getPlayer(id);
                    if (player != null) msg(player, "Your guild reached level " + (level + 1) + "!");
                }
            }
            saveYaml(guilds, "guilds.yml");
        }
        returnDungeonParty(run, null);
    }

    private void failDungeon(DungeonRun run, UUID deadPlayer) {
        if (run.finished) return;
        run.finished = true;
        for (UUID id : run.participants) {
            Player player = Bukkit.getPlayer(id);
            Location back = run.returns.get(id);
            if (id.equals(deadPlayer)) pendingRespawnReturns.put(id, back);
            else if (player != null && back != null) player.teleport(back);
            dungeonByPlayer.remove(id);
            if (player != null) msg(player, "The dungeon run ended. No completion reward was granted.");
        }
        removeDungeonMobs(run);
    }

    private void returnDungeonParty(DungeonRun run, UUID deadPlayer) {
        for (UUID id : run.participants) {
            Player player = Bukkit.getPlayer(id);
            Location back = run.returns.get(id);
            if (id.equals(deadPlayer)) pendingRespawnReturns.put(id, back);
            else if (player != null && back != null) player.teleport(back);
            dungeonByPlayer.remove(id);
        }
        removeDungeonMobs(run);
    }

    private void removeDungeonMobs(DungeonRun run) {
        World world = run.center.getWorld();
        if (world == null) return;
        for (UUID mobId : run.mobs) {
            Entity entity = world.getEntity(mobId);
            if (entity != null) entity.remove();
        }
        run.mobs.clear();
    }

    private void commandBounty(CommandSender sender, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) return;
        if (args.length == 0 || args[0].equalsIgnoreCase("list")) {
            List<String> entries = new ArrayList<>();
            for (String id : bounties.getKeys(false)) {
                String name = bounties.getString(id + ".name", "Unknown");
                double m = bounties.getDouble(id + ".money");
                double r = bounties.getDouble(id + ".rubies");
                if (m > 0 || r > 0) entries.add(name + " (Money: " + money(m) + ", Rubies: " + money(r) + ")");
            }
            msg(player, entries.isEmpty() ? "There are no active bounties." : "Active bounties: " + String.join(" | ", entries));
            return;
        }
        if (args[0].equalsIgnoreCase("set")) {
            if (args.length != 4 || !validCurrency(args[2]) || !validAmount(args[3])) {
                msg(player, "Usage: /bounty set <player> <money|rubies> <amount>");
                return;
            }
            Player target = onlinePlayer(args[1]);
            if (target == null || target.equals(player)) {
                msg(player, "Choose another online player.");
                return;
            }
            String currency = normalizeCurrency(args[2]);
            double value = amount(args[3]);
            if (!takeBalance(player.getUniqueId(), currency, value)) {
                msg(player, "You do not have enough " + currencyName(currency) + ".");
                return;
            }
            String path = target.getUniqueId().toString();
            bounties.set(path + ".name", target.getName());
            bounties.set(path + "." + currency, bounties.getDouble(path + "." + currency) + value);
            saveYaml(bounties, "bounties.yml");
            msg(player, "Bounty placed on " + target.getName() + ": " + money(value) + " " + currencyName(currency) + ".");
            msg(target, "A bounty was placed on you.");
            return;
        }
        msg(player, "Usage: /bounty list or /bounty set <player> <money|rubies> <amount>.");
    }

    private void claimBounty(Player killer, Player victim) {
        String path = victim.getUniqueId().toString();
        double moneyReward = bounties.getDouble(path + ".money");
        double rubyReward = bounties.getDouble(path + ".rubies");
        if (moneyReward <= 0 && rubyReward <= 0) return;
        if (moneyReward > 0) addBalance(killer.getUniqueId(), "money", moneyReward);
        if (rubyReward > 0) addBalance(killer.getUniqueId(), "rubies", rubyReward);
        bounties.set(path, null);
        saveYaml(bounties, "bounties.yml");
        msg(killer, "Bounty claimed! You received " + money(moneyReward) + " Money and " + money(rubyReward) + " Rubies.");
    }

    private void commandDuel(CommandSender sender, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) return;
        if (args.length == 0) {
            msg(player, "Usage: /duel <player>, /duel accept, /duel deny or /duel forfeit.");
            return;
        }
        if (args[0].equalsIgnoreCase("accept")) {
            UUID requesterId = duelRequests.remove(player.getUniqueId());
            Player requester = requesterId == null ? null : Bukkit.getPlayer(requesterId);
            if (requester == null) {
                msg(player, "You do not have a pending duel request.");
                return;
            }
            if (matchByPlayer.containsKey(player.getUniqueId()) || matchByPlayer.containsKey(requester.getUniqueId())) {
                msg(player, "One of you is already in a match.");
                return;
            }
            startDuelMatch(List.of(requester, player), false, null, null);
            return;
        }
        if (args[0].equalsIgnoreCase("deny")) {
            UUID requesterId = duelRequests.remove(player.getUniqueId());
            Player requester = requesterId == null ? null : Bukkit.getPlayer(requesterId);
            msg(player, "Duel request declined.");
            if (requester != null) msg(requester, player.getName() + " declined your duel request.");
            return;
        }
        if (args[0].equalsIgnoreCase("forfeit")) {
            DuelMatch match = matchByPlayer.get(player.getUniqueId());
            if (match == null) {
                msg(player, "You are not in a duel.");
                return;
            }
            int losingTeam = match.teams.getOrDefault(player.getUniqueId(), -1);
            finishMatch(match, 1 - losingTeam, player.getUniqueId());
            return;
        }
        if (args.length != 1) {
            msg(player, "Usage: /duel <player>.");
            return;
        }
        Player target = onlinePlayer(args[0]);
        if (target == null || target.equals(player)) {
            msg(player, "Choose another online player.");
            return;
        }
        if (matchByPlayer.containsKey(player.getUniqueId()) || matchByPlayer.containsKey(target.getUniqueId())) {
            msg(player, "One of you is already in a match.");
            return;
        }
        duelRequests.put(target.getUniqueId(), player.getUniqueId());
        msg(player, "Duel request sent to " + target.getName() + ".");
        msg(target, player.getName() + " challenged you. Use /duel accept or /duel deny.");
    }

    private void commandGuildDuel(CommandSender sender, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) return;
        String currentGuild = guildPath(player.getUniqueId());
        if (args.length == 0) {
            msg(player, "Usage: /gduel <guild>, /gduel accept or /gduel leave.");
            return;
        }
        if (args[0].equalsIgnoreCase("accept")) {
            if (currentGuild == null || !guildLeaderOrAdmin(player, currentGuild)) {
                msg(player, "Only your guild leader can accept a guild duel.");
                return;
            }
            String challenger = guildDuelRequests.remove(currentGuild);
            if (challenger == null) {
                msg(player, "Your guild has no pending challenge.");
                return;
            }
            List<Player> sideA = onlineGuildMembers(challenger);
            List<Player> sideB = onlineGuildMembers(currentGuild);
            if (sideA.isEmpty() || sideB.isEmpty()) {
                msg(player, "Both guilds need at least one online player.");
                return;
            }
            List<Player> all = new ArrayList<>(sideA);
            all.addAll(sideB);
            Map<UUID, Integer> teams = new HashMap<>();
            sideA.forEach(p -> teams.put(p.getUniqueId(), 0));
            sideB.forEach(p -> teams.put(p.getUniqueId(), 1));
            startDuelMatch(all, true, teams, guildName(challenger) + " vs " + guildName(currentGuild));
            return;
        }
        if (args[0].equalsIgnoreCase("leave")) {
            DuelMatch match = matchByPlayer.get(player.getUniqueId());
            if (match == null || !match.guildMatch) {
                msg(player, "You are not in a guild duel.");
                return;
            }
            int team = match.teams.getOrDefault(player.getUniqueId(), -1);
            match.alive.remove(player.getUniqueId());
            matchByPlayer.remove(player.getUniqueId());
            Snapshot snapshot = match.snapshots.remove(player.getUniqueId());
            match.teams.remove(player.getUniqueId());
            restorePlayer(player, snapshot);
            msg(player, "You left the guild duel.");
            checkMatchEnd(match, team);
            return;
        }
        if (currentGuild == null || !guildLeaderOrAdmin(player, currentGuild) || args.length != 1) {
            msg(player, "Only your guild leader can challenge another guild. Usage: /gduel <guild>.");
            return;
        }
        String targetKey = args[0].toLowerCase(Locale.ROOT);
        if (!guilds.contains(targetKey) || targetKey.equals(currentGuild)) {
            msg(player, "That guild does not exist or is your own guild.");
            return;
        }
        guildDuelRequests.put(targetKey, currentGuild);
        msg(player, "Guild duel challenge sent to " + guildName(targetKey) + ".");
        for (Player member : onlineGuildMembers(targetKey)) {
            msg(member, guildName(currentGuild) + " challenged your guild. Your leader can use /gduel accept.");
        }
    }

    private List<Player> onlineGuildMembers(String key) {
        List<Player> result = new ArrayList<>();
        for (String id : guilds.getStringList(key + ".members")) {
            Player player = Bukkit.getPlayer(UUID.fromString(id));
            if (player != null) result.add(player);
        }
        return result;
    }

    private void startDuelMatch(List<Player> players, boolean guildMatch, Map<UUID, Integer> requestedTeams, String name) {
        if (players.size() < 2) return;
        World world = getOrCreateWorld("raft_duels");
        int arenaX = (duelArenaIndex++ * 80) + 10;
        int y = 80;
        buildPlatform(world, arenaX, 0, y, Material.POLISHED_ANDESITE);
        Location center = new Location(world, arenaX + 0.5, y + 1, 0.5);
        DuelMatch match = new DuelMatch(guildMatch, name);
        int index = 0;
        for (Player player : players) {
            int team = requestedTeams == null ? index : requestedTeams.getOrDefault(player.getUniqueId(), index);
            match.teams.put(player.getUniqueId(), team);
            match.alive.add(player.getUniqueId());
            match.snapshots.put(player.getUniqueId(), new Snapshot(player));
            matchByPlayer.put(player.getUniqueId(), match);
            player.getInventory().clear();
            player.getInventory().setArmorContents(new ItemStack[4]);
            player.getInventory().setItemInOffHand(null);
            Location spawn = center.clone().add(team == 0 ? -3 : 3, 0, (index % 3) - 1);
            player.teleport(spawn);
            player.setHealth(player.getMaxHealth());
            player.setFoodLevel(20);
            player.setSaturation(20);
            msg(player, guildMatch ? "Guild duel started: " + name + "." : "Duel started. Fight!");
            index++;
        }
    }

    private void finishMatch(DuelMatch match, int winnerTeam, UUID forfeitingPlayer) {
        if (match.finished) return;
        match.finished = true;
        for (UUID id : new HashSet<>(match.teams.keySet())) {
            Player player = Bukkit.getPlayer(id);
            Snapshot snapshot = match.snapshots.get(id);
            matchByPlayer.remove(id);
            if (player == null || player.isDead()) {
                pendingRestores.put(id, snapshot);
                continue;
            }
            restorePlayer(player, snapshot);
            if (forfeitingPlayer != null && id.equals(forfeitingPlayer)) msg(player, "You forfeited the match.");
            else if (match.teams.get(id) == winnerTeam) msg(player, "You won the match!");
            else msg(player, "The match has ended.");
        }
    }

    private void checkMatchEnd(DuelMatch match, int defeatedTeam) {
        if (match.finished) return;
        boolean team0 = false;
        boolean team1 = false;
        for (UUID id : match.alive) {
            int team = match.teams.getOrDefault(id, -1);
            if (team == 0) team0 = true;
            if (team == 1) team1 = true;
        }
        if (!team0 || !team1) finishMatch(match, team0 ? 0 : 1, null);
    }

    private void restorePlayer(Player player, Snapshot snapshot) {
        if (snapshot == null) return;
        player.teleport(snapshot.location);
        PlayerInventory inventory = player.getInventory();
        inventory.setContents(cloneItems(snapshot.contents));
        inventory.setArmorContents(cloneItems(snapshot.armor));
        inventory.setItemInOffHand(snapshot.offHand == null ? null : snapshot.offHand.clone());
        player.setLevel(snapshot.level);
        player.setExp(snapshot.exp);
        player.setTotalExperience(snapshot.totalExperience);
        player.setFoodLevel(snapshot.food);
        player.setSaturation(snapshot.saturation);
        player.setGameMode(snapshot.gameMode);
        player.setHealth(Math.max(1.0, Math.min(snapshot.health, player.getMaxHealth())));
        pendingRestores.remove(player.getUniqueId());
    }

    private ItemStack[] cloneItems(ItemStack[] items) {
        ItemStack[] copy = new ItemStack[items.length];
        for (int i = 0; i < items.length; i++) copy[i] = items[i] == null ? null : items[i].clone();
        return copy;
    }

    private void commandManage(CommandSender sender, String[] args) {
        if (!admin(sender)) return;
        if (args.length == 0) {
            if (sender instanceof Player player) openManage(player);
            else msg(sender, "Use /manage status, /manage reload or /manage resetworlds confirm.");
            return;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "status" -> msg(sender, "Guilds: " + guilds.getKeys(false).size() + " | Active bounties: "
                    + bounties.getKeys(false).size() + " | Active duels: "
                    + matchByPlayer.values().stream().distinct().count() + " | Dungeon runs: "
                    + dungeonByPlayer.values().stream().distinct().count());
            case "reload" -> {
                reloadConfig();
                msg(sender, "Configuration reloaded.");
            }
            case "resetworlds" -> {
                if (args.length != 2 || !args[1].equals("confirm")) {
                    msg(sender, "This action is destructive. Use /manage resetworlds confirm only after backing up your test worlds.");
                    return;
                }
                resetConfiguredWorlds(sender);
            }
            default -> msg(sender, "Manage commands: status, reload, resetworlds confirm.");
        }
    }

    private void openManage(Player player) {
        Inventory inventory = Bukkit.createInventory(null, 27, MANAGE_TITLE);
        ItemStack filler = menuItem(Material.GRAY_STAINED_GLASS_PANE, " ");
        for (int slot = 0; slot < inventory.getSize(); slot++) inventory.setItem(slot, filler);
        inventory.setItem(10, menuItem(Material.GOLD_INGOT, ChatColor.GOLD + "Economy", "View economy command information."));
        inventory.setItem(12, menuItem(Material.WRITABLE_BOOK, ChatColor.AQUA + "Guilds",
                "Guilds stored: " + guilds.getKeys(false).size()));
        inventory.setItem(14, menuItem(Material.IRON_SWORD, ChatColor.RED + "Dungeons & Duels",
                "Active dungeon runs: " + dungeonByPlayer.values().stream().distinct().count()));
        inventory.setItem(16, menuItem(Material.DIAMOND, ChatColor.GREEN + "Bounties",
                "Active bounty entries: " + bounties.getKeys(false).size()));
        inventory.setItem(22, menuItem(Material.BARRIER, ChatColor.RED + "World Reset",
                "Disabled by default. Configure secondary worlds first."));
        inventory.setItem(26, menuItem(Material.REDSTONE, ChatColor.YELLOW + "Reload Configuration", "Reload config.yml"));
        player.openInventory(inventory);
    }

    private ItemStack menuItem(Material material, String name, String... loreLines) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(name);
        meta.setLore(Arrays.asList(loreLines));
        item.setItemMeta(meta);
        return item;
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (!MANAGE_TITLE.equals(event.getView().getTitle())) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) return;
        switch (event.getRawSlot()) {
            case 10 -> msg(player, "Economy: /bal, /pay, /payrubies, /eco (admin).");
            case 12 -> msg(player, "Guilds: /guild create, invite, accept, info, deposit, withdraw and dungeon.");
            case 14 -> msg(player, "Activities: /dungeon <difficulty>, /duel <player> and /gduel <guild>.");
            case 16 -> msg(player, "Bounties: /bounty list or /bounty set <player> <money|rubies> <amount>.");
            case 22 -> msg(player, "World reset is disabled by default. Configure world-reset in config.yml, then use /manage resetworlds confirm.");
            case 26 -> {
                reloadConfig();
                msg(player, "Configuration reloaded.");
                player.closeInventory();
            }
            default -> { }
        }
    }

    private World getOrCreateWorld(String name) {
        World world = Bukkit.getWorld(name);
        if (world != null) return world;
        WorldCreator creator = new WorldCreator(name);
        creator.type(WorldType.FLAT);
        creator.generateStructures(false);
        world = Bukkit.createWorld(creator);
        if (world == null) throw new IllegalStateException("Could not create world " + name);
        world.setAutoSave(true);
        return world;
    }

    private void buildPlatform(World world, int centerX, int centerZ, int y, Material material) {
        for (int x = -8; x <= 8; x++) {
            for (int z = -8; z <= 8; z++) {
                world.getBlockAt(centerX + x, y - 1, centerZ + z).setType(material, false);
                if (Math.abs(x) == 8 || Math.abs(z) == 8) {
                    world.getBlockAt(centerX + x, y, centerZ + z).setType(Material.GLASS, false);
                    world.getBlockAt(centerX + x, y + 1, centerZ + z).setType(Material.GLASS, false);
                } else {
                    world.getBlockAt(centerX + x, y, centerZ + z).setType(Material.AIR, false);
                    world.getBlockAt(centerX + x, y + 1, centerZ + z).setType(Material.AIR, false);
                }
            }
        }
    }

    private void resetConfiguredWorlds(CommandSender sender) {
        if (!getConfig().getBoolean("world-reset.enabled", false)) {
            msg(sender, "World reset is disabled in config.yml. No worlds were changed.");
            return;
        }
        if (resetState.getBoolean("completed", false)) {
            msg(sender, "The one-time world reset has already been completed.");
            return;
        }
        List<String> worlds = getConfig().getStringList("world-reset.worlds");
        if (worlds.isEmpty()) {
            msg(sender, "No secondary worlds are configured. Nothing was changed.");
            return;
        }
        String defaultWorld = Bukkit.getWorlds().isEmpty() ? "world" : Bukkit.getWorlds().getFirst().getName();
        int reset = 0;
        for (String name : worlds) {
            if (name == null || !name.matches("[A-Za-z0-9_-]{1,48}")
                    || name.equalsIgnoreCase(defaultWorld)
                    || name.equalsIgnoreCase("world_nether")
                    || name.equalsIgnoreCase("world_the_end")
                    || name.equalsIgnoreCase(defaultWorld + "_nether")
                    || name.equalsIgnoreCase(defaultWorld + "_the_end")
                    || name.toLowerCase(Locale.ROOT).endsWith("_nether")
                    || name.toLowerCase(Locale.ROOT).endsWith("_the_end")) {
                msg(sender, "Skipped protected or invalid world: " + name);
                continue;
            }
            World world = Bukkit.getWorld(name);
            if (world != null && world.getEnvironment() != World.Environment.NORMAL) {
                msg(sender, "Skipped non-normal world: " + name);
                continue;
            }
            Path container = Bukkit.getWorldContainer().toPath().toAbsolutePath().normalize();
            Path folder = container.resolve(name).normalize();
            if (!folder.startsWith(container) || !Files.isDirectory(folder)) {
                msg(sender, "Skipped missing or unsafe world folder: " + name);
                continue;
            }
            try {
                if (world != null && !Bukkit.unloadWorld(world, true)) {
                    msg(sender, "Could not safely unload " + name + ". It was not reset.");
                    continue;
                }
                String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
                Path backup = getDataFolder().toPath().resolve("backups").resolve(name + "-" + stamp);
                Files.createDirectories(backup.getParent());
                copyDirectory(folder, backup);
                deleteDirectory(folder);
                WorldCreator creator = new WorldCreator(name);
                creator.environment(World.Environment.NORMAL);
                Bukkit.createWorld(creator);
                reset++;
                msg(sender, "Reset " + name + ". Backup saved to " + getDataFolder().toPath().relativize(backup) + ".");
            } catch (Exception exception) {
                getLogger().severe("Failed to reset world " + name + ": " + exception.getMessage());
                msg(sender, "Could not reset " + name + ". Check the server console.");
            }
        }
        if (reset > 0) {
            resetState.set("completed", true);
            resetState.set("completed-at", LocalDateTime.now().toString());
            resetState.set("worlds", worlds);
            saveYaml(resetState, "reset-state.yml");
        }
        msg(sender, "One-time reset finished. Successfully reset: " + reset
                + ". Protected worlds were not touched."
                + (reset == 0 ? " No reset was completed; you can review the configuration and try again." : ""));
    }

    private void copyDirectory(Path source, Path target) throws IOException {
        try (var paths = Files.walk(source)) {
            for (Path path : paths.toList()) {
                Path destination = target.resolve(source.relativize(path));
                if (Files.isDirectory(path)) Files.createDirectories(destination);
                else Files.copy(path, destination, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
            }
        }
    }

    private void deleteDirectory(Path root) throws IOException {
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        }
    }

    @EventHandler
    public void onEntityDeath(EntityDeathEvent event) {
        UUID mobId = event.getEntity().getUniqueId();
        for (DungeonRun run : new HashSet<>(dungeonByPlayer.values())) {
            if (run.mobs.remove(mobId) && run.mobs.isEmpty() && !run.finished) {
                Bukkit.getScheduler().runTaskLater(this, () -> spawnDungeonWave(run), 60L);
            }
        }
    }

    @EventHandler
    public void onPlayerDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        DungeonRun run = dungeonByPlayer.get(player.getUniqueId());
        if (run != null) {
            event.setKeepInventory(true);
            event.setKeepLevel(true);
            event.getDrops().clear();
            failDungeon(run, player.getUniqueId());
        }

        DuelMatch match = matchByPlayer.get(player.getUniqueId());
        if (match != null && !match.finished) {
            event.setKeepInventory(true);
            event.setKeepLevel(true);
            event.getDrops().clear();
            int team = match.teams.getOrDefault(player.getUniqueId(), -1);
            match.alive.remove(player.getUniqueId());
            pendingRestores.put(player.getUniqueId(), match.snapshots.get(player.getUniqueId()));
            matchByPlayer.remove(player.getUniqueId());
            Bukkit.getScheduler().runTask(this, () -> checkMatchEnd(match, team));
        }

        Player killer = player.getKiller();
        if (killer != null && !killer.equals(player)) claimBounty(killer, player);
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        Location returnLocation = pendingRespawnReturns.remove(id);
        if (returnLocation != null) event.setRespawnLocation(returnLocation);
        Snapshot snapshot = pendingRestores.get(id);
        if (snapshot != null) {
            event.setRespawnLocation(snapshot.location);
            Bukkit.getScheduler().runTask(this, () -> {
                Player player = event.getPlayer();
                Snapshot waiting = pendingRestores.get(id);
                if (waiting != null && player.isOnline()) restorePlayer(player, waiting);
            });
        }
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        Location returnLocation = pendingRespawnReturns.remove(id);
        if (returnLocation != null) {
            Bukkit.getScheduler().runTask(this, () -> {
                if (event.getPlayer().isOnline()) event.getPlayer().teleport(returnLocation);
            });
        }
        Snapshot snapshot = pendingRestores.get(id);
        if (snapshot != null) Bukkit.getScheduler().runTask(this, () -> restorePlayer(event.getPlayer(), snapshot));
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        DungeonRun run = dungeonByPlayer.get(player.getUniqueId());
        if (run != null) failDungeon(run, player.getUniqueId());

        DuelMatch match = matchByPlayer.get(player.getUniqueId());
        if (match != null && !match.finished) {
            pendingRestores.put(player.getUniqueId(), match.snapshots.get(player.getUniqueId()));
            match.alive.remove(player.getUniqueId());
            int team = match.teams.getOrDefault(player.getUniqueId(), -1);
            matchByPlayer.remove(player.getUniqueId());
            Bukkit.getScheduler().runTask(this, () -> checkMatchEnd(match, team));
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            return switch (command.getName().toLowerCase(Locale.ROOT)) {
                case "guild" -> List.of("create", "invite", "accept", "leave", "info", "list", "kick", "deposit", "withdraw", "dungeon");
                case "dungeon" -> List.of("easy", "normal", "hard");
                case "bounty" -> List.of("list", "set");
                case "duel" -> List.of("accept", "deny", "forfeit");
                case "gduel" -> List.of("accept", "leave");
                case "manage" -> List.of("status", "reload", "resetworlds");
                case "eco" -> List.of("money", "rubies");
                default -> Collections.emptyList();
            };
        }
        return Collections.emptyList();
    }

    private static final class DungeonRun {
        private final Location center;
        private final int difficulty;
        private final String difficultyName;
        private final String guildKey;
        private final Set<UUID> participants = new HashSet<>();
        private final Set<UUID> mobs = new HashSet<>();
        private final Map<UUID, Location> returns = new HashMap<>();
        private int wave = 0;
        private boolean finished = false;

        private DungeonRun(Location center, int difficulty, String difficultyName, String guildKey) {
            this.center = center;
            this.difficulty = difficulty;
            this.difficultyName = difficultyName;
            this.guildKey = guildKey;
        }
    }

    private static final class DuelMatch {
        private final boolean guildMatch;
        private final String name;
        private final Map<UUID, Integer> teams = new HashMap<>();
        private final Map<UUID, Snapshot> snapshots = new HashMap<>();
        private final Set<UUID> alive = new HashSet<>();
        private boolean finished = false;

        private DuelMatch(boolean guildMatch, String name) {
            this.guildMatch = guildMatch;
            this.name = name;
        }
    }

    private static final class Snapshot {
        private final Location location;
        private final ItemStack[] contents;
        private final ItemStack[] armor;
        private final ItemStack offHand;
        private final int level;
        private final int totalExperience;
        private final float exp;
        private final int food;
        private final float saturation;
        private final double health;
        private final GameMode gameMode;

        private Snapshot(Player player) {
            this.location = player.getLocation().clone();
            this.contents = cloneArray(player.getInventory().getContents());
            this.armor = cloneArray(player.getInventory().getArmorContents());
            ItemStack held = player.getInventory().getItemInOffHand();
            this.offHand = held == null ? null : held.clone();
            this.level = player.getLevel();
            this.totalExperience = player.getTotalExperience();
            this.exp = player.getExp();
            this.food = player.getFoodLevel();
            this.saturation = player.getSaturation();
            this.health = player.getHealth();
            this.gameMode = player.getGameMode();
        }

        private static ItemStack[] cloneArray(ItemStack[] items) {
            ItemStack[] copy = new ItemStack[items.length];
            for (int i = 0; i < items.length; i++) copy[i] = items[i] == null ? null : items[i].clone();
            return copy;
        }
    }
}
