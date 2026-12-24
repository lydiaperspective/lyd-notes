package com.lyd.notes

import org.junit.Assert.assertEquals
import org.junit.Test

class AddressTest {
    @Test fun acceptsLanAddress() = assertEquals("http://192.168.1.10:8080", normalizeAddress("192.168.1.10:8080"))
    @Test fun acceptsHttps() = assertEquals("https://notes.example.com", normalizeAddress(" https://notes.example.com/ "))
    @Test(expected = IllegalArgumentException::class) fun rejectsPath() { normalizeAddress("https://example.com/webui") }
    @Test(expected = IllegalArgumentException::class) fun rejectsCredentials() { normalizeAddress("https://user:password@example.com") }
    @Test(expected = IllegalArgumentException::class) fun rejectsPort() { normalizeAddress("http://example.com:99999") }
}
