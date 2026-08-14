package com.isaac.livingtribunalstaff;

import org.bukkit.plugin.java.JavaPlugin;

public final class LivingTribunalStaff extends JavaPlugin {

    @Override
    public void onEnable() {
        StaffOfTheLivingTribunal staff = new StaffOfTheLivingTribunal(this);
        getServer().getPluginManager().registerEvents(staff, this);

        var cmd = getCommand("livingtribunalstaff");
        if (cmd != null) {
            cmd.setExecutor(staff);
        } else {
            getLogger().warning("Command 'livingtribunalstaff' not found in plugin.yml!");
        }
    }
}
