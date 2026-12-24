package net.foxmcloud.clientresetpacket;

/**
 * Tests for the pure decision logic behind issue #36. They need no game and no test framework: run with
 * {@code ./gradlew logicTest} (also part of {@code ./gradlew build}). Exits non-zero on the first failure.
 */
public final class ResetSendGuardTest {

	private static int checks;

	private static void check(boolean condition, String what) {
		checks++;
		if (!condition) {
			throw new AssertionError("FAILED: " + what);
		}
	}

	/** Stand-in for a Connection with the mixin's flag. */
	private static final class FakeConnection implements ResetSendGuard.Holder {
		private boolean resetting;
		private boolean requested;
		private boolean sawLogin;

		@Override
		public void clientresetpacket$setResetting(boolean resetting) {
			this.resetting = resetting;
		}

		@Override
		public boolean clientresetpacket$isResetting() {
			return resetting;
		}

		@Override
		public void clientresetpacket$setResetRequested(boolean requested) {
			this.requested = requested;
		}

		@Override
		public boolean clientresetpacket$isResetRequested() {
			return requested;
		}

		@Override
		public void clientresetpacket$setSawLogin(boolean sawLogin) {
			this.sawLogin = sawLogin;
		}

		@Override
		public boolean clientresetpacket$sawLogin() {
			return sawLogin;
		}

		boolean marked() {
			return resetting || requested || sawLogin;
		}
	}

	public static void main(String[] args) {
		// Truth table: only (resetting, PLAY packet, LOGIN channel) is dropped.
		for (int bits = 0; bits < 8; bits++) {
			boolean resetting = (bits & 4) != 0, play = (bits & 2) != 0, login = (bits & 1) != 0;
			boolean expected = resetting && play && login;
			check(ResetSendGuard.shouldDrop(resetting, play, login) == expected,
					"shouldDrop(resetting=" + resetting + ", play=" + play + ", login=" + login + ") == " + expected);
		}

		// Login-handshake packets are never dropped, even while armed and on a LOGIN channel.
		check(!ResetSendGuard.shouldDrop(true, false, true), "a LOGIN-protocol packet (reset acknowledgement, handshake) passes");
		// Connections that were not reset by this mod are never affected (normal play, normal login).
		check(!ResetSendGuard.shouldDrop(false, true, true), "a PLAY packet on an unreset connection passes");
		// Once the new login is done the channel is PLAY again and play packets flow.
		check(!ResetSendGuard.shouldDrop(true, true, false), "a PLAY packet on a PLAY channel passes after the new login");

		// Auto-read: a dropped packet whose protocol differed from the queued one had auto-read turned off by vanilla.
		check(ResetSendGuard.mustRestoreAutoRead(true), "auto-read is restored when vanilla had disabled it");
		check(!ResetSendGuard.mustRestoreAutoRead(false), "auto-read is left alone otherwise");

		// Flag lifecycle: arm, disarm (failure path), re-arm (second switch on the same connection).
		FakeConnection connection = new FakeConnection();
		check(!connection.clientresetpacket$isResetting(), "a new connection is not armed");
		ResetSendGuard.arm(connection);
		check(connection.clientresetpacket$isResetting(), "arm sets the flag");
		ResetSendGuard.disarm(connection);
		check(!connection.clientresetpacket$isResetting(), "disarm clears the flag (reset failed)");
		ResetSendGuard.arm(connection);
		check(connection.clientresetpacket$isResetting(), "a second reset re-arms the same connection");

		// Objects that are not connections are ignored instead of throwing.
		ResetSendGuard.arm(new Object());
		ResetSendGuard.disarm(null);
		check(true, "arm/disarm ignore non-connections");

		// 1.18.2: PLAY packets sent after the reset packet arrived but before the render thread ran the reset.
		for (int bits = 0; bits < 8; bits++) {
			boolean requested = (bits & 4) != 0, play = (bits & 2) != 0, channelPlay = (bits & 1) != 0;
			boolean expected = requested && play && channelPlay;
			check(ResetSendGuard.shouldDropBeforeReset(requested, play, channelPlay) == expected,
					"shouldDropBeforeReset(requested=" + requested + ", play=" + play + ", channelPlay=" + channelPlay + ") == " + expected);
		}
		check(!ResetSendGuard.shouldDropBeforeReset(true, false, true), "a LOGIN-protocol packet is never dropped before the reset");

		// The new login is finished only when the channel is PLAY again after it was LOGIN.
		check(!ResetSendGuard.loginFinished(true, false), "PLAY before the reset switched to LOGIN is not 'finished'");
		check(!ResetSendGuard.loginFinished(false, true), "LOGIN is not 'finished'");
		check(ResetSendGuard.loginFinished(true, true), "PLAY after LOGIN is 'finished'");

		// Recognising the reset packet: fml:handshake channel, non-empty payload, first byte 98.
		check(ResetSendGuard.RESET_LOGIN_INDEX == 98, "reset login index is 98");
		check(ResetSendGuard.isResetPayload(true, true, 98), "fml:handshake payload starting with 98 is the reset");
		check(!ResetSendGuard.isResetPayload(false, true, 98), "another channel starting with 98 is not the reset");
		check(!ResetSendGuard.isResetPayload(true, true, 1), "another fml:handshake message (mod list reply) is not the reset");
		check(!ResetSendGuard.isResetPayload(true, true, 0), "fml:handshake message 0 is not the reset");
		check(!ResetSendGuard.isResetPayload(true, false, 98), "an empty payload is not the reset");

		// Mark lifecycle on a fake connection.
		FakeConnection c = new FakeConnection();
		ResetSendGuard.resetRequested(c, true);
		check(c.clientresetpacket$isResetRequested(), "reset packet in PLAY marks the connection");
		ResetSendGuard.clearResetRequested(c);
		check(!c.marked(), "a failed clear removes the mark");
		ResetSendGuard.resetRequested(c, false);
		check(!c.clientresetpacket$isResetRequested(), "a reset packet outside PLAY does not mark the connection");

		// Reset fails after arming: disarm clears every flag.
		ResetSendGuard.resetRequested(c, true);
		ResetSendGuard.arm(c);
		c.clientresetpacket$setSawLogin(true);
		ResetSendGuard.disarm(c);
		check(!c.marked(), "disarm (reset failed) clears mark, guard and LOGIN memory");

		// Disconnect clears everything, even if the reset was never handled.
		ResetSendGuard.resetRequested(c, true);
		ResetSendGuard.connectionClosed(c);
		check(!c.marked(), "disconnect clears a mark whose reset was never handled");

		// Two resets in a row on one connection.
		ResetSendGuard.resetRequested(c, true);
		ResetSendGuard.arm(c);
		c.clientresetpacket$setSawLogin(true);
		// new login done: the mixin clears the flags
		c.clientresetpacket$setResetting(false);
		c.clientresetpacket$setResetRequested(false);
		c.clientresetpacket$setSawLogin(false);
		check(!c.marked(), "after the new login nothing is marked");
		ResetSendGuard.resetRequested(c, true);
		check(c.clientresetpacket$isResetRequested() && !c.clientresetpacket$sawLogin(), "a second reset marks the same connection again");
		ResetSendGuard.connectionClosed(c);
		ResetSendGuard.resetRequested(new Object(), true);
		ResetSendGuard.clearResetRequested(null);
		check(true, "new calls ignore non-connections");

		System.out.println("ResetSendGuardTest: " + checks + " checks passed");
	}
}
