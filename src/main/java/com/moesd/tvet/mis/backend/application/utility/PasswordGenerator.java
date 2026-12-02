package com.moesd.tvet.mis.backend.application.utility;

import java.security.SecureRandom;

/**
 * Random initial login passwords (sent by SMS / email on approval).
 * 12 characters with at least one lowercase, uppercase, digit and special character, so they meet
 * the password rule of the change-password page. Look-alike characters (0/O, 1/l/I) are left out
 * because the password is read off a phone, and only SMS-safe special characters are used.
 */
public final class PasswordGenerator {

	private static final String LOWER = "abcdefghijkmnopqrstuvwxyz";
	private static final String UPPER = "ABCDEFGHJKLMNPQRSTUVWXYZ";
	private static final String DIGITS = "23456789";
	private static final String SPECIAL = "@$!*?";
	private static final String ALL = LOWER + UPPER + DIGITS + SPECIAL;
	private static final int LENGTH = 12;
	private static final SecureRandom RANDOM = new SecureRandom();

	private PasswordGenerator() {
	}

	public static String generate() {
		char[] password = new char[LENGTH];
		password[0] = pick(LOWER);
		password[1] = pick(UPPER);
		password[2] = pick(DIGITS);
		password[3] = pick(SPECIAL);
		for (int i = 4; i < LENGTH; i++) {
			password[i] = pick(ALL);
		}
		// shuffle so the required characters are not always at the start
		for (int i = LENGTH - 1; i > 0; i--) {
			int j = RANDOM.nextInt(i + 1);
			char tmp = password[i];
			password[i] = password[j];
			password[j] = tmp;
		}
		return new String(password);
	}

	private static char pick(String chars) {
		return chars.charAt(RANDOM.nextInt(chars.length()));
	}
}
