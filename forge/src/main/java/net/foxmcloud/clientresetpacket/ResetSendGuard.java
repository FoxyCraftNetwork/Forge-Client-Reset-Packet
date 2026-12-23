package net.foxmcloud.clientresetpacket;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Fixes issue #36 ("Can't serialize unregistered packet" during a server switch).
 *
 * <p>The race: {@link ClientReset#handleReset} runs on the Netty thread and switches the connection to the LOGIN
 * protocol. The client thread can still be sending PLAY packets (movement, a mod's custom payload). Vanilla's
 * {@code Connection#send} reads the channel's protocol on the calling thread and only later, on the Netty thread,
 * encodes the packet. If the reset ran in between, the encoder sees a PLAY packet on a LOGIN channel and the
 * connection is closed. (If the calling thread read the protocol <em>after</em> the reset, vanilla's
 * {@code doSendPacket} would instead flip the channel back to PLAY and break the new login.)</p>
 *
 * <p>The guard: once a reset has switched a connection to LOGIN, a PLAY packet that reaches {@code doSendPacket}
 * while the channel is still LOGIN belongs to the server the player just left, so it is dropped. LOGIN packets
 * (the reset acknowledgement and the whole new handshake) are never touched. The guard is per connection, only
 * does anything while the live channel protocol is LOGIN, and switches itself off as soon as the channel is back
 * in PLAY. It is also cleared if the reset fails; a closed connection is simply discarded with its flag.</p>
 *
 * <p>The decision itself is a pure function so it can be unit tested without the game.</p>
 */
public final class ResetSendGuard {

	private static final Logger LOGGER = LogManager.getLogger();

	/** Implemented by {@code MixinConnectionSend}: one flag per {@code Connection}. */
	public interface Holder {
		void clientresetpacket$setResetting(boolean resetting);

		boolean clientresetpacket$isResetting();
	}

	private ResetSendGuard() {
	}

	/**
	 * @param resetting      the connection was reset by this mod and has not finished logging in again
	 * @param packetIsPlay   the packet being sent belongs to the PLAY protocol
	 * @param channelIsLogin the channel's protocol, read now on the Netty thread, is LOGIN
	 */
	public static boolean shouldDrop(boolean resetting, boolean packetIsPlay, boolean channelIsLogin) {
		return resetting && packetIsPlay && channelIsLogin;
	}

	/**
	 * Vanilla's {@code sendPacket} turns auto-read off when the packet's protocol differs from the channel's, and
	 * relies on {@code doSendPacket} switching the protocol (which turns it back on). A dropped packet skips that
	 * switch, so auto-read has to be turned back on here or the connection would stop reading.
	 */
	public static boolean mustRestoreAutoRead(boolean packetProtocolDiffersFromQueued) {
		return packetProtocolDiffersFromQueued;
	}

	/** Called by the reset just before it switches the connection to LOGIN (Netty thread). Takes Object so tests need no game classes. */
	public static void arm(Object connection) {
		if (connection instanceof Holder holder) {
			holder.clientresetpacket$setResetting(true);
		}
	}

	/** Called when the reset fails, and by the mixin once the channel is back in PLAY. */
	public static void disarm(Object connection) {
		if (connection instanceof Holder holder) {
			holder.clientresetpacket$setResetting(false);
		}
	}

	/** Debug log only; dropped packets are expected and harmless. */
	public static void logDropped(Object packet) {
		LOGGER.debug(ClientReset.RESETMARKER, "Dropped stale play packet {} queued before the server switch", packet.getClass().getSimpleName());
	}
}
