/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

/** Eligible pages keep a bounded page viewport when the header and page floor need a scrolling stack. */
internal fun mainWholePageWhenTight(page: Page, section: String): Boolean =
    page == Page.LIBRARY || page == Page.MANUAL || (page == Page.SETTINGS && (section == "" || section == "scraper"))
