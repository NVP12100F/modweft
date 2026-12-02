package net.neoforged.neoforge.event.entity.player;

import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.player.Player;

public class PlayerXpEvent extends net.neoforged.bus.api.Event {
    public static class PickupXp extends PlayerXpEvent {
        private final Player player;
        private final ExperienceOrb orb;
        private boolean canceled;

        public PickupXp(Player player, ExperienceOrb orb) {
            this.player = player;
            this.orb = orb;
        }

        public Player getEntity() {
            return player;
        }

        public ExperienceOrb getOrb() {
            return orb;
        }

        public boolean isCanceled() {
            return canceled;
        }

        public void setCanceled(boolean canceled) {
            this.canceled = canceled;
        }
    }
}
