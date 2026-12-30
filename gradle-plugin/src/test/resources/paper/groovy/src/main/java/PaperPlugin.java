import org.bukkit.Bukkit;
import org.bukkit.scheduler.BukkitRunnable;

public class PaperPlugin extends PaperBasePlugin {
    @Override
    public void onEnable() {
        new BukkitRunnable() {
            @Override
            public void run() {
                Bukkit.shutdown();
            }
        }.runTask(this);
    }
}