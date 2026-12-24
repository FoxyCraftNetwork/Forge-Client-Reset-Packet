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

	/** Implemented by {@code MixinConnectionSend}: the per-{@code Connection} state of the guard. */
	public interface Holder {
		void clientresetpacket$setResetting(boolean resetting);

		boolean clientresetpacket$isResetting();

		/** 1.18.2: the reset packet has arrived on the Netty thread, but the reset has not started yet. */
		void clientresetpacket$setResetRequested(boolean requested);

		boolean clientresetpacket$isResetRequested();

		/** The channel has been in LOGIN since the guard was armed; the next time it is PLAY the new login is done. */
		void clientresetpacket$setSawLogin(boolean sawLogin);

		boolean clientresetpacket$sawLogin();
	}

	/** Login index of the reset packet ({@code S2CReset}), as registered in {@link ClientReset#init}. */
	public static final int RESET_LOGIN_INDEX = 98;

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
	 * 1.18.2 only. Unlike 1.19.2 and 1.20.1, this version handles the reset on the render thread, so between the
	 * reset packet arriving and the reset running the channel is still PLAY. The proxy (Ambassador) has already
	 * switched its side of the connection to LOGIN when it sent the reset, so a PLAY packet sent in that window
	 * reaches a proxy that decodes it as LOGIN, fails, and answers with a LOGIN disconnect. The client, still in
	 * PLAY, cannot read that disconnect ("Packet 0/0 (ClientboundAddEntityPacket) ... extra bytes"). Such packets
	 * belong to the server the player is leaving, so they are dropped.
	 *
	 * @param resetRequested the reset packet was seen and the reset has not started yet
	 * @param packetIsPlay   the packet being sent belongs to the PLAY protocol
	 * @param channelIsPlay  the channel's protocol, read now on the Netty thread, is still PLAY
	 */
	public static boolean shouldDropBeforeReset(boolean resetRequested, boolean packetIsPlay, boolean channelIsPlay) {
		return resetRequested && packetIsPlay && channelIsPlay;
	}

	/**
	 * Whether the new login is finished: the channel is back in PLAY <em>after</em> it was in LOGIN. Without the
	 * "was in LOGIN" part, the time before the reset switches the protocol (channel still PLAY) would look the same.
	 */
	public static boolean loginFinished(boolean channelIsPlay, boolean sawLogin) {
		return channelIsPlay && sawLogin;
	}

	/**
	 * Recognises the reset packet: a custom payload on {@code fml:handshake} whose first byte is the reset's login
	 * index. {@code payload} is only read by absolute index, so its reader index does not move; the caller passes a
	 * copy (see {@code ClientboundCustomPayloadPacket#getData}) and releases it. Pure so it can be unit tested.
	 *
	 * @param channelIsHandshake the payload's channel is {@code fml:handshake}
	 * @param payloadReadable    the payload has at least one byte
	 * @param firstByte          the payload's first byte (ignored when not readable)
	 */
	public static boolean isResetPayload(boolean channelIsHandshake, boolean payloadReadable, int firstByte) {
		return channelIsHandshake && payloadReadable && firstByte == RESET_LOGIN_INDEX;
	}

	/**
	 * Called on the Netty thread when the reset packet arrives (see {@code MixinConnectionSend}). Ignored on a
	 * connection that is not in PLAY: after a reset the connection logs in again, and a stray copy must not arm it.
	 */
	public static void resetRequested(Object connection, boolean channelIsPlay) {
		if (channelIsPlay && connection instanceof Holder holder) {
			holder.clientresetpacket$setResetRequested(true);
		}
	}

	/** Called when the reset gives up before it starts, so PLAY packets are no longer dropped. */
	public static void clearResetRequested(Object connection) {
		if (connection instanceof Holder holder) {
			holder.clientresetpacket$setResetRequested(false);
		}
	}

	/** Called when the connection closes: nothing may stay marked on a dead connection. */
	public static void connectionClosed(Object connection) {
		disarm(connection);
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
			holder.clientresetpacket$setResetRequested(false);
			holder.clientresetpacket$setSawLogin(false);
		}
	}

	/** Debug log only; dropped packets are expected and harmless. */
	public static void logDropped(Object packet) {
		LOGGER.debug(ClientReset.RESETMARKER, "Dropped stale play packet {} queued before the server switch", packet.getClass().getSimpleName());
	}
}
