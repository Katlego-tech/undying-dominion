package com.undyingdominion.persistence;

import static org.junit.jupiter.api.Assertions.assertNotNull;

import org.junit.jupiter.api.Test;

/**
 * Saves on a phone run under Termux, where sqlite-jdbc detects Android ({@code uname -o}) and loads its
 * native library from {@code Linux-Android/<arch>}. sqlite-jdbc 3.53.x stopped shipping those, so saving
 * failed on the phone with an UnsatisfiedLinkError. This keeps an upgrade from dropping them again.
 */
class SqliteNativesTest {

    @Test
    void theDriverShipsTheAndroidNativesTermuxLoads() {
        for (String arch : new String[] {"aarch64", "arm"}) {
            String path = "/org/sqlite/native/Linux-Android/" + arch + "/libsqlitejdbc.so";
            assertNotNull(org.sqlite.JDBC.class.getResource(path),
                    "sqlite-jdbc must ship " + path + " or saving fails on Termux");
        }
    }
}
