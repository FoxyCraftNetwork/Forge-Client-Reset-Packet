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

		@Override
		public void clientresetpacket$setResetting(boolean resetting) {
			this.resetting = resetting;
		}

		@Override
		public boolean clientresetpacket$isResetting() {
			return resetting;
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

		System.out.println("ResetSendGuardTest: " + checks + " checks passed");
	}
}
