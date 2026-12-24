package net.foxmcloud.clientresetpacket.mixin;

import io.netty.channel.Channel;
import net.foxmcloud.clientresetpacket.ClientDisconnectScreen;
import net.foxmcloud.clientresetpacket.ResetSendGuard;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Client-only (listed under "client" in mixins.clientresetpacket.json).
 * If the connection drops while the client is still on the "Negotiating..." screen left by a reset
 * (e.g. mismatched mods or a timeout on the new backend), show the disconnect reason instead of
 * leaving the player stuck on that screen.
 */
@Mixin(Connection.class)
public class MixinNetworkManager {

    @Shadow private Channel channel;
    @Shadow private Component disconnectedReason;

    /**
     * @author danorris709 / FoxyCraftNetwork
     * @reason Leave the reset's negotiating screen when the connection closes. The channel is still closed on the
     *         calling thread as in vanilla; the screen change is moved to the render thread (issue #37).
     */
    @Overwrite
    public void disconnect(Component reason) {
        // Clear the #36 guard and the 1.18.2 "reset requested" mark, also when the channel is already closed.
        ResetSendGuard.connectionClosed(this);
        if (this.channel.isOpen()) {
            this.channel.close().awaitUninterruptibly();
            this.disconnectedReason = reason;

            // May be called from the Netty thread; this hops to the render thread before touching any screen.
            ClientDisconnectScreen.showIfNegotiating(this.disconnectedReason);
        }
    }
}
