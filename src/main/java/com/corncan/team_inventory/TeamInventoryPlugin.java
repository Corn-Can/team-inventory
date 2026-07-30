package com.corncan.team_inventory;

import io.fairyproject.FairyLaunch;
import io.fairyproject.log.Log;
import io.fairyproject.plugin.Plugin;

@FairyLaunch
public class TeamInventoryPlugin extends Plugin {

    @Override
    public void onPluginEnable() {
        Log.info("Plugin Enabled.");
    }

}
