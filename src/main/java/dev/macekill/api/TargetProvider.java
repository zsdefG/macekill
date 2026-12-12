package dev.macekill.api;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * Add-on hook for target selection: the Target module registers one of these, and every consumer
 * (MaceAura's melee, teleport strike and charge lock) asks it instead of running its own scan. When
 * no provider is registered consumers fall back to their built-in targeting.
 */
public interface TargetProvider {

    /** The target currently locked by the module, or {@code null}. */
    LivingEntity current();

    /** Picks (or keeps) a target within {@code reach} from the given candidates. */
    LivingEntity acquire(Player player, Vec3 eye, double reach, List<LivingEntity> candidates);

    /** The module's configured search radius. */
    double range();

    /** Scans the world with the module's filters, writing candidates into {@code out}. */
    void scan(Player player, net.minecraft.client.multiplayer.ClientLevel level, Vec3 eye,
              double widest, List<LivingEntity> out);

    /** Picks a teleport-strike target, using the same filters as {@link #acquire}. */
    LivingEntity acquireTp(Player player, Vec3 eye, double reach, List<LivingEntity> candidates);

    /**
     * Same as {@link #acquire} for a search made from somewhere other than the camera (a charge
     * landing point): the module drops the fov gate and the crosshair ranking, exactly like the
     * former {@code Options#fromRemoteEye()}.
     */
    default LivingEntity acquireRemote(Player player, Vec3 eye, double reach, List<LivingEntity> candidates) {
        return acquire(player, eye, reach, candidates);
    }
}
