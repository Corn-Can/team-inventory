package com.corncan.team_inventory.managers;

import io.fairyproject.container.InjectableComponent;
import io.fairyproject.mc.scheduler.MCSchedulers;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scoreboard.Team;

import javax.annotation.PostConstruct;
import java.util.*;

@InjectableComponent
public class TeamShareManager {
    // 隊伍紀錄
    private final Set<String> sharedTeams = new HashSet<>();
    private final Map<String, ItemStack[]> teamInventories = new HashMap<>();

    public void enableTeam(String teamName) {
        sharedTeams.add(teamName);
    }

    public void disableTeam(String teamName) {
        sharedTeams.remove(teamName);
    }

    public void saveInventory(String teamName, ItemStack[] contents) {
        teamInventories.put(teamName, contents);
    }

    public ItemStack[] getInventory(String teamName) {
        return teamInventories.get(teamName);
    }

    public boolean hasTeam(String teamName) {
        return sharedTeams.contains(teamName);
    }


//    @PostConstruct
//    public void startPolling() {
//        MCSchedulers.getGlobalScheduler().scheduleAtFixedRate(() -> {
//            for (Player targetPlayer : Bukkit.getOnlinePlayers()) {
//                Team targetTeam = targetPlayer.getScoreboard().getTeam(targetPlayer.getName());
//                if (targetTeam != null && sharedTeams.contains(targetTeam.getName())) {
//                    String targetTeamName = targetTeam.getName();
//                    ItemStack[] targetInventory = targetPlayer.getInventory().getContents();
//                    ItemStack[] teamInventory = teamInventories.get(targetTeamName);
//                    if (teamInventory != null && !Arrays.equals(targetInventory, teamInventory)) {
//                        targetPlayer.getInventory().setContents(teamInventory);
//                    }
//                }
//            }
//        }, 1L, 1L);
//    }
}
