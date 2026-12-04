package me.essde342.authgate;

import org.bukkit.Bukkit;
import org.bukkit.GameRule;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.security.GeneralSecurityException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

public final class AuthGatePlugin extends JavaPlugin {
    private static final Pattern ALLOWED_PASSWORD = Pattern.compile("[A-Za-z0-9]+");

    private final Map<UUID, AuthSession> sessions = new ConcurrentHashMap<>();

    private Database database;
    private World authWorld;

    @Override
    public void onEnable() {
        saveDefaultConfig();

        try {
            database = new Database(getDataFolder().toPath().resolve("auth.db"));
            database.open();
            createAuthWorld();
        } catch (Exception exception) {
            getLogger().severe("Не удалось запустить AuthGate: " + exception.getMessage());
            exception.printStackTrace();
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        getServer().getPluginManager().registerEvents(new AuthListener(this), this);
        getLogger().info("AuthGate включён. Мир авторизации: " + authWorld.getName());
    }

    @Override
    public void onDisable() {
        for (Map.Entry<UUID, AuthSession> entry : sessions.entrySet()) {
            AuthSession session = entry.getValue();
            session.cancelRegistrationTimeout();

            Player player = Bukkit.getPlayer(entry.getKey());
            if (player != null && session.getState() != AuthSession.State.AUTHENTICATED) {
                session.setState(AuthSession.State.AUTHENTICATED);
                returnPlayerToOriginalLocation(player, session);
            }
        }

        sessions.clear();

        if (database != null) {
            database.close();
        }
    }

    private void createAuthWorld() {
        String worldName = getConfig().getString("auth-world-name", "auth_void");
        authWorld = Bukkit.getWorld(worldName);

        if (authWorld == null) {
            WorldCreator creator = new WorldCreator(worldName);
            creator.environment(World.Environment.NORMAL);
            creator.generator(new VoidWorldGenerator());
            creator.generateStructures(false);
            authWorld = Bukkit.createWorld(creator);
        }

        if (authWorld == null) {
            throw new IllegalStateException("Не удалось создать пустой мир " + worldName);
        }

        authWorld.setGameRule(GameRule.DO_MOB_SPAWNING, false);
        authWorld.setGameRule(GameRule.DO_WEATHER_CYCLE, false);
        authWorld.setGameRule(GameRule.DO_DAYLIGHT_CYCLE, false);
        authWorld.setStorm(false);
        authWorld.setThundering(false);
        authWorld.setDifficulty(org.bukkit.Difficulty.PEACEFUL);
        authWorld.setKeepSpawnInMemory(false);
    }

    public void beginAuthentication(Player player) {
        UUID playerId = player.getUniqueId();
        Location originalLocation = player.getLocation().clone();

        // If a server restart happened while a player was in the auth world,
        // do not save that temporary location as their real destination.
        if (originalLocation.getWorld() == authWorld) {
            originalLocation = Bukkit.getWorlds().getFirst().getSpawnLocation();
        }

        AuthSession session = new AuthSession(
                originalLocation,
                player.getAllowFlight(),
                player.isFlying(),
                player.hasGravity(),
                player.isInvulnerable()
        );
        sessions.put(playerId, session);

        player.setFallDistance(0.0F);
        player.setVelocity(new org.bukkit.util.Vector(0, 0, 0));
        player.setGravity(false);
        player.setInvulnerable(true);
        // Allow hovering so Paper does not trigger its "Flying is not enabled" check,
        // but do not switch the player into the flying state.
        player.setAllowFlight(true);
        player.setFlying(false);
        player.teleport(getAuthSpawn(), PlayerTeleportEvent.TeleportCause.PLUGIN);
        player.sendMessage("Проверяем аккаунт...");

        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            Optional<Account> loadedAccount = Optional.empty();
            Exception databaseError = null;

            try {
                loadedAccount = database.findAccount(playerId);
            } catch (Exception exception) {
                databaseError = exception;
            }

            Optional<Account> accountResult = loadedAccount;
            Exception errorResult = databaseError;

            Bukkit.getScheduler().runTask(this, () -> {
                Player onlinePlayer = Bukkit.getPlayer(playerId);
                if (onlinePlayer == null || sessions.get(playerId) != session) {
                    return;
                }

                if (errorResult != null) {
                    getLogger().severe("Ошибка чтения аккаунта " + playerId + ": " + errorResult.getMessage());
                    onlinePlayer.kickPlayer("Не удалось проверить аккаунт. Попробуйте позже.");
                    return;
                }

                if (accountResult.isPresent()) {
                    session.setAccount(accountResult.get());
                    session.setState(AuthSession.State.LOGIN);
                    onlinePlayer.sendMessage("§eАккаунт найден. §fВведите пароль в чат для входа.");
                } else {
                    session.setState(AuthSession.State.REGISTER);
                    onlinePlayer.sendMessage("§aДобро пожаловать! §fВведите новый пароль в чат для регистрации.");
                    onlinePlayer.sendMessage("§7Разрешены только английские буквы и цифры. На регистрацию даётся "
                            + getRegistrationTimeoutSeconds() + " секунд.");
                    onlinePlayer.sendMessage("§7Длина пароля: от " + getMinPasswordLength()
                            + " до " + getMaxPasswordLength() + " символов.");
                    startRegistrationTimeout(playerId, session);
                }
            });
        });
    }

    private void startRegistrationTimeout(UUID playerId, AuthSession session) {
        long timeoutTicks = getRegistrationTimeoutSeconds() * 20L;
        session.setRegistrationTimeout(Bukkit.getScheduler().runTaskLater(this, () -> {
            if (sessions.get(playerId) != session || session.getState() == AuthSession.State.AUTHENTICATED) {
                return;
            }

            Player player = Bukkit.getPlayer(playerId);
            if (player != null) {
                player.kickPlayer("Время на регистрацию истекло.");
            }
        }, timeoutTicks));
    }

    public void handleChatInput(UUID playerId, String input) {
        Player player = Bukkit.getPlayer(playerId);
        AuthSession session = sessions.get(playerId);

        if (player == null || session == null || session.getState() == AuthSession.State.AUTHENTICATED) {
            return;
        }

        switch (session.getState()) {
            case CHECKING, PROCESSING -> player.sendMessage("§eПодождите, выполняется проверка...");
            case REGISTER -> register(player, session, input);
            case LOGIN -> login(player, session, input);
            case AUTHENTICATED -> {
                // Nothing to do.
            }
        }
    }

    private void register(Player player, AuthSession session, String password) {
        if (!ALLOWED_PASSWORD.matcher(password).matches()) {
            player.sendMessage("§cПароль может содержать только английские буквы и цифры.");
            return;
        }

        if (password.length() < getMinPasswordLength() || password.length() > getMaxPasswordLength()) {
            player.sendMessage("§cДлина пароля должна быть от " + getMinPasswordLength()
                    + " до " + getMaxPasswordLength() + " символов.");
            return;
        }

        session.setState(AuthSession.State.PROCESSING);
        player.sendMessage("§eСоздаём аккаунт...");

        UUID playerId = player.getUniqueId();
        String playerName = player.getName();
        int iterations = getPbkdf2Iterations();

        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            PasswordHasher.PasswordData passwordData = null;
            Optional<Account> existingAccount = Optional.empty();
            Exception error = null;
            boolean created = false;

            try {
                passwordData = PasswordHasher.create(password, iterations);
                created = database.createAccount(
                        playerId,
                        playerName,
                        passwordData.salt(),
                        passwordData.hash(),
                        passwordData.iterations()
                );
                if (!created) {
                    existingAccount = database.findAccount(playerId);
                }
            } catch (Exception exception) {
                error = exception;
            }

            PasswordHasher.PasswordData savedPassword = passwordData;
            Optional<Account> foundAccount = existingAccount;
            Exception registrationError = error;
            boolean accountCreated = created;

            Bukkit.getScheduler().runTask(this, () -> {
                Player onlinePlayer = Bukkit.getPlayer(playerId);
                if (onlinePlayer == null || sessions.get(playerId) != session) {
                    return;
                }

                if (registrationError != null) {
                    getLogger().severe("Ошибка регистрации " + playerId + ": " + registrationError.getMessage());
                    session.setState(AuthSession.State.REGISTER);
                    onlinePlayer.sendMessage("§cНе удалось сохранить аккаунт. Попробуйте ещё раз.");
                    return;
                }

                if (!accountCreated) {
                    if (foundAccount.isPresent()) {
                        session.setAccount(foundAccount.get());
                        session.setState(AuthSession.State.LOGIN);
                        session.cancelRegistrationTimeout();
                        onlinePlayer.sendMessage("§eАккаунт уже существует. Введите пароль для входа.");
                    } else {
                        session.setState(AuthSession.State.REGISTER);
                        onlinePlayer.sendMessage("§cНе удалось создать аккаунт. Попробуйте ещё раз.");
                    }
                    return;
                }

                getLogger().info("Зарегистрирован аккаунт " + playerName);
                completeAuthentication(onlinePlayer, session, "Регистрация завершена! Вы вошли на сервер.");
            });
        });
    }

    private void login(Player player, AuthSession session, String password) {
        if (!ALLOWED_PASSWORD.matcher(password).matches()) {
            player.sendMessage("§cПароль может содержать только английские буквы и цифры.");
            return;
        }

        Account account = session.getAccount();
        if (account == null) {
            player.kickPlayer("Не удалось загрузить аккаунт. Перезайдите на сервер.");
            return;
        }

        session.setState(AuthSession.State.PROCESSING);
        player.sendMessage("§eПроверяем пароль...");

        UUID playerId = player.getUniqueId();
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            boolean valid = false;
            Exception error = null;

            try {
                valid = PasswordHasher.verify(
                        password,
                        account.salt(),
                        account.passwordHash(),
                        account.iterations()
                );
            } catch (GeneralSecurityException | IllegalArgumentException exception) {
                error = exception;
            }

            boolean passwordValid = valid;
            Exception verificationError = error;

            Bukkit.getScheduler().runTask(this, () -> {
                Player onlinePlayer = Bukkit.getPlayer(playerId);
                if (onlinePlayer == null || sessions.get(playerId) != session) {
                    return;
                }

                if (verificationError != null) {
                    getLogger().severe("Ошибка проверки пароля " + playerId + ": " + verificationError.getMessage());
                    session.setState(AuthSession.State.LOGIN);
                    onlinePlayer.sendMessage("§cНе удалось проверить пароль. Попробуйте ещё раз.");
                    return;
                }

                if (passwordValid) {
                    completeAuthentication(onlinePlayer, session, "Вы успешно вошли на сервер!");
                    return;
                }

                int attempts = session.incrementFailedLoginAttempts();
                int remaining = getLoginMaxAttempts() - attempts;

                if (remaining <= 0) {
                    onlinePlayer.kickPlayer("Вы использовали все " + getLoginMaxAttempts()
                            + " попыток входа.");
                    return;
                }

                session.setState(AuthSession.State.LOGIN);
                onlinePlayer.sendMessage("§cНеверный пароль. Осталось попыток: " + remaining + ".");
                onlinePlayer.sendMessage("§eПопробуйте ещё раз.");
            });
        });
    }

    private void completeAuthentication(Player player, AuthSession session, String message) {
        session.setState(AuthSession.State.AUTHENTICATED);
        session.cancelRegistrationTimeout();
        returnPlayerToOriginalLocation(player, session);
        sessions.remove(player.getUniqueId(), session);
        player.sendMessage("§a" + message);
    }

    private void returnPlayerToOriginalLocation(Player player, AuthSession session) {
        Location destination = session.getReturnLocation();
        if (destination.getWorld() == null
                || Bukkit.getWorld(destination.getWorld().getName()) == null) {
            destination = Bukkit.getWorlds().getFirst().getSpawnLocation();
        }

        boolean teleported = player.teleport(destination, PlayerTeleportEvent.TeleportCause.PLUGIN);
        if (!teleported) {
            player.teleport(Bukkit.getWorlds().getFirst().getSpawnLocation(), PlayerTeleportEvent.TeleportCause.PLUGIN);
        }

        player.setFallDistance(0.0F);
        player.setVelocity(new org.bukkit.util.Vector(0, 0, 0));
        player.setGravity(session.hadGravity());
        player.setInvulnerable(session.wasInvulnerable());

        // Reset active flight only in creative: a player must not return from
        // authentication stuck hovering. Preserve spectator and plugin-granted flight.
        boolean creativeMode = player.getGameMode() == org.bukkit.GameMode.CREATIVE;
        boolean canFlyByGameMode = creativeMode
                || player.getGameMode() == org.bukkit.GameMode.SPECTATOR;
        player.setAllowFlight(session.wasAllowFlight() || canFlyByGameMode);
        player.setFlying(!creativeMode && session.wasFlying());
    }

    public void handleQuit(UUID playerId) {
        AuthSession session = sessions.remove(playerId);
        if (session != null) {
            session.cancelRegistrationTimeout();
        }
    }

    public boolean isAwaitingAuthentication(UUID playerId) {
        AuthSession session = sessions.get(playerId);
        return session != null && session.getState() != AuthSession.State.AUTHENTICATED;
    }

    public World getAuthWorld() {
        return authWorld;
    }

    public Location getAuthSpawn() {
        return new Location(authWorld, 0.5, 100.0, 0.5, 0.0F, 0.0F);
    }

    public int getLoginMaxAttempts() {
        return Math.max(1, getConfig().getInt("login-max-attempts", 5));
    }

    public int getRegistrationTimeoutSeconds() {
        return Math.max(1, getConfig().getInt("registration-timeout-seconds", 60));
    }

    public int getMinPasswordLength() {
        return Math.max(1, getConfig().getInt("min-password-length", 4));
    }

    public int getMaxPasswordLength() {
        return Math.max(getMinPasswordLength(), getConfig().getInt("max-password-length", 32));
    }

    private int getPbkdf2Iterations() {
        return Math.max(10_000, getConfig().getInt("pbkdf2-iterations", 210_000));
    }
}
