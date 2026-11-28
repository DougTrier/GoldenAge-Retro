/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

/**
 * Learning which lettered button a controller sends (Doug, 2026-09-27: "Ask once"; INV-179). Handhelds disagree: the
 * Odin's controller sends Android's X for the button marked Y and Y for the button marked X. So nothing is assumed from
 * the model: the first time an unknown controller presses X or Y, the user is asked to press the button marked Y, and
 * that answer says which of the two codes is Y for that controller from then on.
 *
 * Pure: the caller supplies the controller's stored key, the codes and what the user answered.
 */
class ControllerButtons(private val xCode: Int, private val yCode: Int) {
    /** What to do with one X or Y key from a controller. */
    sealed interface Decision {
        /** Pass the key on as [keyCode] (unchanged, or swapped for a controller whose Y sends X). */
        data class Pass(val keyCode: Int) : Decision
        /** Ask "press the button marked Y" for [controller]; the key itself does nothing. */
        data class Ask(val controller: String) : Decision
        /** The answer: [controller] sends [yKeyCode] for Y. Record it; the key itself does nothing. */
        data class Learned(val controller: String, val yKeyCode: Int) : Decision
        /** Part of the question (the answer's other half, or a key while asking): nothing happens. */
        data object Swallow : Decision
    }

    /**
     * [controller] is the controller's stored key, or null when the key did not come from a game controller (a keyboard,
     * or an injected key): those pass unchanged and are never asked about. [known] is its learned Y code, if any;
     * [asking] is the controller currently being asked; [declined] is true when the user chose Not now this session.
     */
    fun decide(controller: String?, keyCode: Int, down: Boolean, known: Int?, asking: String?, declined: Boolean): Decision {
        if (keyCode != xCode && keyCode != yCode || controller == null) return Decision.Pass(keyCode)
        if (asking == controller) return if (down) Decision.Swallow else Decision.Learned(controller, keyCode)
        if (asking != null) return Decision.Swallow
        return when {
            known == yCode -> Decision.Pass(keyCode)
            known == xCode -> Decision.Pass(if (keyCode == xCode) yCode else xCode)
            declined -> Decision.Pass(keyCode)
            down -> Decision.Ask(controller)
            else -> Decision.Swallow
        }
    }
}
