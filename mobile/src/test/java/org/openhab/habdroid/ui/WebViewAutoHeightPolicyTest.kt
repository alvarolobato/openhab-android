/*
 * Copyright (c) 2010-2024 Contributors to the openHAB project
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */

package org.openhab.habdroid.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebViewAutoHeightPolicyTest {
    @Test
    fun convertsCssPixelsToPhysicalPixels() {
        val policy = WebViewAutoHeightPolicy(10000)
        assertEquals(750, policy.onReportedHeight(300.0, 2.5f))
    }

    @Test
    fun roundsUpAndIgnoresInvalidValues() {
        val policy = WebViewAutoHeightPolicy(10000)
        assertNull(policy.onReportedHeight(Double.NaN, 2f))
        assertNull(policy.onReportedHeight(0.0, 2f))
        assertNull(policy.onReportedHeight(-5.0, 2f))
        assertNull(policy.onReportedHeight(100.0, 0f))
        assertEquals(201, policy.onReportedHeight(100.2, 2f))
    }

    @Test
    fun sameHeightIsNotApplied() {
        val policy = WebViewAutoHeightPolicy(10000)
        assertEquals(200, policy.onReportedHeight(100.0, 2f))
        assertNull(policy.onReportedHeight(100.0, 2f))
    }

    @Test
    fun canShrink() {
        val policy = WebViewAutoHeightPolicy(10000)
        policy.onReportedHeight(500.0, 1f)
        assertEquals(120, policy.onReportedHeight(120.0, 1f))
    }

    @Test
    fun clampsToMaximum() {
        val policy = WebViewAutoHeightPolicy(1000)
        assertEquals(1000, policy.onReportedHeight(5000.0, 1f))
        assertNull(policy.onReportedHeight(6000.0, 1f))
    }

    @Test
    fun freezesWhenHeightKeepsGrowingByTheSameAmount() {
        val policy = WebViewAutoHeightPolicy(1000000)
        var h = 100.0
        var applied = 0
        repeat(20) {
            if (policy.onReportedHeight(h, 1f) != null) applied++
            h += 40.0
        }
        assertTrue(policy.frozen)
        assertTrue(applied < 20)
        assertNull(policy.onReportedHeight(100000.0, 1f))
    }

    @Test
    fun irregularGrowthDoesNotFreeze() {
        val policy = WebViewAutoHeightPolicy(1000000)
        var h = 100.0
        for (step in listOf(10, 50, 7, 90, 20, 200, 33, 61)) {
            h += step
            assertEquals(h.toInt(), policy.onReportedHeight(h, 1f))
        }
        assertFalse(policy.frozen)
    }

    @Test
    fun resetUnfreezes() {
        val policy = WebViewAutoHeightPolicy(1000000)
        var h = 100.0
        repeat(20) {
            policy.onReportedHeight(h, 1f)
            h += 40.0
        }
        policy.reset()
        assertFalse(policy.frozen)
        assertFalse(policy.hasHeight)
        assertEquals(50, policy.onReportedHeight(50.0, 1f))
    }

    @Test
    fun emptyPageOnlyForDifferentUrl() {
        assertTrue(WebViewAutoHeightPolicy.needsEmptyPageBeforeLoad(null, "https://a/x"))
        assertTrue(WebViewAutoHeightPolicy.needsEmptyPageBeforeLoad("https://a/x", "https://a/y"))
        assertFalse(WebViewAutoHeightPolicy.needsEmptyPageBeforeLoad("https://a/x", "https://a/x"))
    }

    @Test
    fun originAndMessageParsing() {
        assertEquals("https://h.example", WebViewAutoHeightPolicy.originOf("https://h.example/static/p.html?a=1"))
        assertEquals("http://10.0.0.1:8080", WebViewAutoHeightPolicy.originOf("http://10.0.0.1:8080/x"))
        assertNull(WebViewAutoHeightPolicy.originOf("about:blank"))
        assertEquals(123.0, WebViewAutoHeightPolicy.parseHeight(" 123 "))
        assertNull(WebViewAutoHeightPolicy.parseHeight("abc"))
        assertNull(WebViewAutoHeightPolicy.parseHeight(null))
    }
}
