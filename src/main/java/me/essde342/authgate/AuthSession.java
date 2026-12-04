package me.essde342.authgate;

import org.bukkit.Location;
import org.bukkit.scheduler.BukkitTask;

final class AuthSession {
    enum State {
        CHECKING,
        REGISTER,
        LOGIN,
        PROCESSING,
        AUTHENTICATED
    }

    private final Location returnLocation;
    private final boolean wasAllowFlight;
    private final boolean wasFlying;

    private State state = State.CHECKING;
    private Account account;
    private int failedLoginAttempts;
    private BukkitTask registrationTimeout;

    AuthSession(Location returnLocation, boolean wasAllowFlight, boolean wasFlying) {
        this.returnLocation = returnLocation;
        this.wasAllowFlight = wasAllowFlight;
        this.wasFlying = wasFlying;
    }

    Location getReturnLocation() {
        return returnLocation;
    }

    boolean wasAllowFlight() {
        return wasAllowFlight;
    }

    boolean wasFlying() {
        return wasFlying;
    }

    State getState() {
        return state;
    }

    void setState(State state) {
        this.state = state;
    }

    Account getAccount() {
        return account;
    }

    void setAccount(Account account) {
        this.account = account;
    }

    int incrementFailedLoginAttempts() {
        return ++failedLoginAttempts;
    }

    void setRegistrationTimeout(BukkitTask registrationTimeout) {
        this.registrationTimeout = registrationTimeout;
    }

    void cancelRegistrationTimeout() {
        if (registrationTimeout != null) {
            registrationTimeout.cancel();
            registrationTimeout = null;
        }
    }
}
