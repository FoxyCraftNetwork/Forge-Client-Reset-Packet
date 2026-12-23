package gg.chaldea.client.reset.packet.mixin;

import gg.chaldea.client.reset.packet.ClientDisconnectScreen;
import io.netty.channel.Channel;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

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
    @OnlyIn(Dist.CLIENT)
    public void disconnect(Component p_150718_1_) {
        if (this.channel.isOpen()) {
            this.channel.close().awaitUninterruptibly();
            this.disconnectedReason = p_150718_1_;

            // May be called from the Netty thread; this hops to the render thread before touching any screen.
            ClientDisconnectScreen.showIfNegotiating(this.disconnectedReason);
        }
    }
}
