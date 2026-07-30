package com.corncan.team_inventory.utils;


import com.corncan.team_inventory.managers.TeamShareManager;
import io.fairyproject.container.InjectableComponent;
import io.fairyproject.bukkit.listener.RegisterAsListener;
import io.fairyproject.container.PreDestroy;
import io.fairyproject.log.Log;
import io.fairyproject.mc.scheduler.MCSchedulers;
import io.fairyproject.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Trident;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockDispenseArmorEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.enchantment.EnchantItemEvent;
import org.bukkit.event.entity.*;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scoreboard.Team;

import javax.annotation.PostConstruct;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 隊伍共用背包同步器。
 *
 * 設計核心(取代 1.21.10 還沒有的 PlayerInventorySlotChangeEvent):
 *
 *  A) 事件即時同步 —— 對「常見、高頻率的操作」掛對應事件,
 *     動作發生後延遲 1 tick 呼叫 {@link #syncIfChanged},確保玩家體感零延遲。
 *
 *  syncIfChanged 內部用「內容比對」自然做到 debounce:
 *  同一 tick 內多個事件重複觸發,只有第一次真的會跑隊伍廣播邏輯,其餘都會在
 *  Arrays.equals 檢查後直接跳過,符合「先做便宜的檢查,再做昂貴的操作」原則。
 */
@InjectableComponent
@RegisterAsListener
public class InventorySyncListener implements Listener {

    private final TeamShareManager teamManager;

    /** 每個玩家「上一次已知的背包內容」快照,用來跟目前內容比對是否有變化 */
    private final Map<UUID, ItemStack[]> lastKnownSnapshot = new ConcurrentHashMap<>();

    /**
     * 當隊友正在開著某個容器 GUI(合成台/附魔台/箱子等)時,
     * 不能直接對他 setContents(),否則可能造成客戶端 state-id 不同步而被踢。
     * 這裡先暫存「應該套用的最新內容」,等他關閉視窗(InventoryCloseEvent)時再補套用。
     */
    private final Map<UUID, ItemStack[]> pendingApply = new ConcurrentHashMap<>();

    private static final long THROTTLE_INTERVAL_MILLIS = 50L;

    private static final java.util.Set<String> INVENTORY_MUTATING_COMMANDS = java.util.Set.of(
            "give", "minecraft:give",
            "clear", "minecraft:clear",
            "item", "minecraft:item",
            "replaceitem", "minecraft:replaceitem",
            "enchant", "minecraft:enchant"
    );

    public InventorySyncListener(TeamShareManager teamManager) {
        this.teamManager = teamManager;
    }

    // ============================================================
    // 定期快照比對(兜底層,涵蓋指令與所有未預期來源)
    // ============================================================

    @PreDestroy
    public void stop() {
        lastKnownSnapshot.clear();
        pendingApply.clear();
    }

    // ============================================================
    // 核心同步邏輯(所有事件與定期輪詢最終都呼叫這個方法)
    // ============================================================

    /**
     * 比對玩家目前背包內容與快取快照,若不同才真的執行隊伍廣播與儲存。
     * 這個 equals 比對本身很便宜,可以放心讓多個事件重複呼叫。
     */
    private void syncIfChanged(Player player, String reason) {
        Team team = player.getScoreboard().getEntryTeam(player.getName());
        UUID uuid = player.getUniqueId();

        if (team == null || !teamManager.hasTeam(team.getName())) {
            lastKnownSnapshot.remove(uuid); // 玩家已離隊,清除快取避免誤判
            return;
        }

        ItemStack[] current = player.getInventory().getContents();
        ItemStack[] cached = lastKnownSnapshot.get(uuid);

        if (Arrays.equals(current, cached)) {
            return; // 沒有實際變化,略過(debounce)
        }

        ItemStack[] snapshot = cloneContents(current);
        lastKnownSnapshot.put(uuid, snapshot);

        teamManager.saveInventory(team.getName(), snapshot);
        for (Player targetPlayer : Bukkit.getOnlinePlayers()) {
            if (targetPlayer.equals(player)) continue;
            Team targetTeam = targetPlayer.getScoreboard().getEntryTeam(targetPlayer.getName());
            if (targetTeam != null && targetTeam.equals(team)) {
                applyOrDefer(targetPlayer, snapshot);
            }
        }
        Log.debug("syncIfChanged via " + reason);
        // 如果 Log.debug 沒有輸出(Fairy 預設不一定印出 debug 訊息),
        // 可暫時改用下面這行確認輪詢/同步真的有在跑:
        // Bukkit.getLogger().info("[TeamInv] sync " + player.getName() + " via " + reason);
    }

    /**
     * 玩家目前沒開任何容器 GUI 時(玩家自己的物品欄畫面,頂端類型固定是 CRAFTING)
     * 才直接套用;否則先記錄起來,等對方關閉視窗再補套用,避免弄壞客戶端交易狀態。
     */
    private void applyOrDefer(Player targetPlayer, ItemStack[] snapshot) {
        boolean hasContainerOpen = targetPlayer.getOpenInventory().getTopInventory().getType() != InventoryType.CRAFTING;
        if (hasContainerOpen) {
            pendingApply.put(targetPlayer.getUniqueId(), cloneContents(snapshot));
            return;
        }
        targetPlayer.getInventory().setContents(cloneContents(snapshot));
        lastKnownSnapshot.put(targetPlayer.getUniqueId(), cloneContents(snapshot)); // 避免下次輪詢誤判成「他自己改的」
    }

    private ItemStack[] cloneContents(ItemStack[] source) {
        ItemStack[] copy = new ItemStack[source.length];
        for (int i = 0; i < source.length; i++) {
            copy[i] = source[i] == null ? null : source[i].clone();
        }
        return copy;
    }

    /** 延遲 1 tick 呼叫 syncIfChanged,避免抓到「動作尚未真正完成」的舊背包內容 */
    private void scheduleSync(Player player, String reason) {
        MCSchedulers.getEntityScheduler(player).schedule(() -> {
            if (player.isOnline()) {
                syncIfChanged(player, reason);
            }
        }, 1L);
    }

    // ============================================================
    // 即時同步
    // ============================================================

    @EventHandler
    public void onProjectileLaunch(ProjectileLaunchEvent event) {
        if (event.getEntity() instanceof Trident trident) {
            if (trident.getShooter() instanceof Player player) {
                scheduleSync(player, "onProjectileLaunch");
            }
        }
    }

    @EventHandler
    public void onPlayerAnimation(PlayerAnimationEvent event) {
        Player player = event.getPlayer();
        syncIfChanged(player, "Animation-throttled");
    }

    @EventHandler
    public void playerItemHeld(PlayerItemHeldEvent event){
        scheduleSync(event.getPlayer(), "playerItemHeld");
    }

    @EventHandler
    public void onEggThrow(PlayerEggThrowEvent event){
        scheduleSync(event.getPlayer(), "onEggThrow");
    }

    @EventHandler
    public void onPickupArrow(PlayerPickupArrowEvent event){
        scheduleSync(event.getPlayer(), "onPickupArrow");
    }


    @EventHandler
    public void onPlayerDropItem(PlayerDropItemEvent event) {
        scheduleSync(event.getPlayer(), "onPlayerDropItem");
    }

    @EventHandler
    public void onPlayerPickupItem(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player) {
            scheduleSync(player, "onPlayerPickupItem");
        }
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player) {
            scheduleSync(player, "onInventoryClick");
        }
    }

    @EventHandler
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player) {
            scheduleSync(player, "onInventoryDrag");
        }
    }

    /**
     * 關閉任何容器視窗(合成台/附魔台/箱子等)。這裡處理兩件事:
     * 1. 補套用剛剛被延後的隊伍同步內容(見 applyOrDefer)。
     * 2. 玩家自己因為「退回未完成合成的材料」等操作造成的背包變化,立刻同步出去,
     *    不用等最多 1 秒的輪詢,直接解決「跳出合成/附魔 GUI 沒同步導致東西看起來被吃掉」的問題。
     */
    @EventHandler
    public void onInventoryClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        UUID uuid = player.getUniqueId();
        MCSchedulers.getEntityScheduler(player).schedule(() -> {
            if (!player.isOnline()) return;
            ItemStack[] deferred = pendingApply.remove(uuid);
            if (deferred != null) {
                player.getInventory().setContents(cloneContents(deferred));
                lastKnownSnapshot.put(uuid, cloneContents(deferred));
            }
            syncIfChanged(player, "onInventoryClose");
        }, 1L);
    }

    /** 合成台合成完成 —— CraftItemEvent 有自己獨立的 HandlerList,onInventoryClick 抓不到,必須另外掛 */
    @EventHandler
    public void onCraftItem(CraftItemEvent event) {
        if (event.getWhoClicked() instanceof Player player) {
            scheduleSync(player, "onCraftItem");
        }
    }

    /** 創造模式編輯背包 —— 同樣是獨立 HandlerList,必須另外掛 */
    @EventHandler
    public void onInventoryCreative(InventoryCreativeEvent event) {
        if (event.getWhoClicked() instanceof Player player) {
            scheduleSync(player, "onInventoryCreative");
        }
    }

    /** 鍛造台(附魔書升級、盔甲/工具附魔轉移等)—— 獨立 HandlerList,必須另外掛 */
    @EventHandler
    public void onSmithItem(SmithItemEvent event) {
        if (event.getWhoClicked() instanceof Player player) {
            scheduleSync(player, "onSmithItem");
        }
    }

    /** 附魔台消耗經驗與青金石,結果變化(非 InventoryClickEvent 子類別,獨立事件) */
    @EventHandler
    public void onEnchantItem(EnchantItemEvent event) {
        scheduleSync(event.getEnchanter(), "onEnchantItem");
    }

    @EventHandler
    public void onPlayerSwapHandItem(PlayerSwapHandItemsEvent event) {
        scheduleSync(event.getPlayer(), "onPlayerSwapHandItem");
    }

    @EventHandler
    public void onBlockPlace(BlockPlaceEvent event) {
        scheduleSync(event.getPlayer(), "onBlockPlace");
    }

    @EventHandler
    public void onItemConsume(PlayerItemConsumeEvent event) {
        scheduleSync(event.getPlayer(), "onItemConsume");
    }

    /** 工具/裝備耐久歸零損壞消失 */
    @EventHandler
    public void onItemBreak(PlayerItemBreakEvent event) {
        scheduleSync(event.getPlayer(), "onItemBreak");
    }

    /** 裝水/清空水桶,替換手上物品 */
    @EventHandler
    public void onBucketFill(PlayerBucketFillEvent event) {
        scheduleSync(event.getPlayer(), "onBucketFill");
    }

    @EventHandler
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        scheduleSync(event.getPlayer(), "onBucketEmpty");
    }

    /** 釣魚釣到戰利品直接進入背包 */
    @EventHandler
    public void onFish(PlayerFishEvent event) {
        if (event.getState() == PlayerFishEvent.State.CAUGHT_FISH) {
            scheduleSync(event.getPlayer(), "onFish");
        }
    }

    /** 剪羊毛,羊毛直接進背包 */
    @EventHandler
    public void onShear(PlayerShearEntityEvent event) {
        scheduleSync(event.getPlayer(), "onShear");
    }

    /** 免破壞收成(甜莓叢等),物品直接進背包 */
    @EventHandler
    public void onHarvest(PlayerHarvestBlockEvent event) {
        scheduleSync(event.getPlayer(), "onHarvest");
    }

    /** 射箭消耗背包中的箭 */
    @EventHandler
    public void onShootBow(EntityShootBowEvent event) {
        if (event.getEntity() instanceof Player player) {
            scheduleSync(player, "onShootBow");
        }
    }

    /** 對盔甲架存取/交換裝備,不經過玩家自己的背包 GUI,容易被忽略 */
    @EventHandler
    public void onArmorStandManipulate(PlayerArmorStandManipulateEvent event) {
        scheduleSync(event.getPlayer(), "onArmorStandManipulate");
    }

    /** 發射器自動幫玩家穿裝備 */
    @EventHandler
    public void onDispenseArmor(BlockDispenseArmorEvent event) {
        if (event.getTargetEntity() instanceof Player player) {
            scheduleSync(player, "onDispenseArmor");
        }
    }

    /**
     * 放置「實體」而非方塊會消耗背包物品但不會觸發 BlockPlaceEvent,
     * 例如:船、礦車、盔甲架、終界水晶。這是 Paper 專屬的通用事件。
     */
    @EventHandler
    public void onEntityPlace(EntityPlaceEvent event) {
        if (event.getPlayer() != null) {
            scheduleSync(event.getPlayer(), "onEntityPlace");
        }
    }

    /** 展示框、畫、拴繩栓 —— 部分版本 EntityPlaceEvent 涵蓋不到,額外掛一個保險 */
    @EventHandler
    public void onHangingPlace(HangingPlaceEvent event) {
        if (event.getPlayer() != null) {
            scheduleSync(event.getPlayer(), "onHangingPlace");
        }
    }

    // ============================================================
    // 指令攔截(即時反應層的其中一種來源;真正保底靠上面的定期輪詢)
    // ============================================================

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCommandPreprocess(PlayerCommandPreprocessEvent event) {
        Player player = event.getPlayer();
        String raw = event.getMessage().substring(1).trim();
        String label = raw.isEmpty() ? "" : raw.split("\\s+")[0].toLowerCase();
        if (INVENTORY_MUTATING_COMMANDS.contains(label)) {
            // 指令實際生效通常在同一 tick 內完成,延遲久一點(2 tick)確保抓到最終結果
            MCSchedulers.getGlobalScheduler().schedule(() -> syncIfChanged(player, "onCommandPreprocess"), 2L);
        }
    }

    // ============================================================
    // 死亡 / 重生 —— 避免共用背包被「死亡清空」污染整個隊伍
    // ============================================================

    /**
     * 因為背包是隊伍共用資源,死亡掉落等於「憑空刪除全隊道具」,
     * 這裡強制關閉掉落、保留背包,交由共用機制管理物品損耗規則。
     * 如果你的玩法就是希望死亡真的會掉東西,拿掉這段,
     * 並改成:掉落後先不要同步(見下方 onPlayerRespawn 的還原邏輯)。
     */
    @EventHandler
    public void onPlayerDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        Team team = player.getScoreboard().getEntryTeam(player.getName());
        if (team != null && teamManager.hasTeam(team.getName())) {
            event.setKeepInventory(true);
            event.getDrops().clear();
            event.setDroppedExp(0);
        }
    }

    /** 重生後把隊伍共用內容重新塞回去,確保重生畫面顯示正確(keepInventory 有時客戶端顯示會延遲刷新) */
    @EventHandler
    public void onPlayerRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        Team team = player.getScoreboard().getEntryTeam(player.getName());
        if (team == null || !teamManager.hasTeam(team.getName())) {
            return;
        }
        ItemStack[] saved = teamManager.getInventory(team.getName());
        if (saved == null) {
            return;
        }
        MCSchedulers.getEntityScheduler(player).schedule(() -> {
            if (player.isOnline()) {
                player.getInventory().setContents(cloneContents(saved));
            }
        }, 1L);
    }

    // ============================================================
    // 加入 / 離開
    // ============================================================

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        Team team = player.getScoreboard().getEntryTeam(player.getName());
        if (team != null && teamManager.hasTeam(team.getName())) {
            ItemStack[] tempInventory = teamManager.getInventory(team.getName());
            if (tempInventory != null) {
                ItemStack[] copy = cloneContents(tempInventory);
                player.getInventory().setContents(copy);
                lastKnownSnapshot.put(player.getUniqueId(), cloneContents(copy));
            }
        }
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        lastKnownSnapshot.remove(uuid);
        pendingApply.remove(uuid);
        event.getPlayer().sendMessage("離開遊戲");
    }
}