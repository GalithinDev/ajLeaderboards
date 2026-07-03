package us.ajg0702.leaderboards.hooks;

import net.william278.husksync.event.BukkitSyncCompleteEvent;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import us.ajg0702.leaderboards.LeaderboardPlugin;

import java.util.UUID;

public class HuskSyncListener implements Listener {

    private final LeaderboardPlugin plugin;

    public HuskSyncListener(LeaderboardPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler
    public void onSyncComplete(BukkitSyncCompleteEvent event) {
        UUID playerId = event.getUser().getUuid();
        plugin.finishHuskSyncWait(playerId);

        if(!plugin.getAConfig().getBoolean("update-stats")) return;
        if(!plugin.getAConfig().getBoolean("update-on-join")) return;

        Player player = Bukkit.getPlayer(playerId);
        if(player == null) return;

        plugin.getTopManager().submit(() -> plugin.getCache().updatePlayerStats(player));
    }
}
