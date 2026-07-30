package com.corncan.team_inventory.commands;

import com.corncan.team_inventory.managers.TeamShareManager;
import io.fairyproject.bukkit.command.event.BukkitCommandContext;
import io.fairyproject.command.BaseCommand;
import io.fairyproject.command.annotation.Arg;
import io.fairyproject.command.annotation.Command;
import io.fairyproject.container.InjectableComponent;

@InjectableComponent
@Command("teamshare")
public class TeamShareCmd extends BaseCommand {
    private final TeamShareManager manager;
    public TeamShareCmd(TeamShareManager manager) {
        this.manager = manager;
    }

    @Command("#")
    public void onCmd(BukkitCommandContext ctx, @Arg ("team") String teamName, @Arg ("enable") boolean isEnable) {
        if (isEnable) {
            manager.enableTeam(teamName);
            ctx.getPlayer().sendMessage("隊伍 " + teamName + " 的共用背包已開啟。");
        }
        else {
            manager.disableTeam(teamName);
            ctx.getPlayer().sendMessage("隊伍 " + teamName + " 的共用背包已關閉。");
        }
    }
}