package me.essde342.authgate;

record Account(String playerName, String salt, String passwordHash, int iterations) {
}
