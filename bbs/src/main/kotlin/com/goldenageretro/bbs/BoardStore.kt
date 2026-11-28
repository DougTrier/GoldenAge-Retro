/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs

import java.security.SecureRandom

/**
 * The SYSOP's message boards (INV-145, INV-211). A board is open to every connected friend or private to the friends the
 * SYSOP assigns; its identifier is random, so a private board cannot be found by guessing a name or a number. Bounded:
 * [MAX_BOARDS] boards, [MAX_POSTS] posts each (the oldest goes first). Posts are stored only here, on the SYSOP's device.
 * Held in memory; the app persists it with the BBS's data.
 */
class BoardStore(private val clock: () -> Long) {
    data class Board(val id: String, val name: String, val isPrivate: Boolean, val members: Set<String>)
    data class Post(val id: String, val fromName: String, val fromKey: String, val text: String, val at: Long)

    private val boards = LinkedHashMap<String, Board>()
    private val posts = HashMap<String, ArrayDeque<Post>>()
    private val random = SecureRandom()

    fun all(): List<Board> = boards.values.toList()

    fun create(name: String, isPrivate: Boolean): Board {
        require(boards.size < MAX_BOARDS) { "at most $MAX_BOARDS boards" }
        val clean = CallFrame.cleanName(name)
        require(clean.isNotEmpty()) { "a board needs a name" }
        val board = Board(newId(), clean, isPrivate, emptySet())
        boards[board.id] = board
        posts[board.id] = ArrayDeque()
        return board
    }

    fun rename(id: String, name: String) { boards[id]?.let { boards[id] = it.copy(name = CallFrame.cleanName(name).ifEmpty { it.name }) } }
    fun remove(id: String) { boards.remove(id); posts.remove(id) }
    fun assign(id: String, friend: String) { boards[id]?.let { boards[id] = it.copy(members = it.members + friend) } }
    fun unassign(id: String, friend: String) { boards[id]?.let { boards[id] = it.copy(members = it.members - friend) } }

    /** Whether [friend] (a key fingerprint in hex) may see and use board [id]; false for boards that do not exist. */
    fun open(id: String, friend: String): Boolean = boards[id]?.let { !it.isPrivate || friend in it.members } ?: false

    /** The boards [friend] may see; a private board they are not assigned to is not in the list, not even by name. */
    fun visibleTo(friend: String): List<Board> = boards.values.filter { open(it.id, friend) }

    fun posts(id: String): List<Post> = posts[id]?.toList() ?: emptyList()

    fun addPost(id: String, fromName: String, fromKey: String, text: String): Post? {
        val list = posts[id] ?: return null
        val post = Post(newId(), fromName, fromKey, text, clock())
        list.addLast(post)
        while (list.size > MAX_POSTS) list.removeFirst()
        return post
    }

    fun deletePost(boardId: String, postId: String) { posts[boardId]?.removeAll { it.id == postId } }

    private fun newId(): String = ByteArray(8).also(random::nextBytes).joinToString("") { "%02x".format(it) }

    /** The boards without their posts, for the BBS's state (INV-275); each board's posts are saved on their own ([postsForm]). */
    fun save(): List<Map<String, Any?>> = boards.values.map {
        mapOf("id" to it.id, "name" to it.name, "private" to it.isPrivate, "members" to it.members.sorted())
    }

    /** One board's posts as plain values, oldest first. */
    fun postsForm(id: String): List<Map<String, Any?>> = posts(id).map {
        mapOf("id" to it.id, "fromName" to it.fromName, "fromKey" to it.fromKey, "text" to it.text, "at" to it.at)
    }

    companion object {
        const val MAX_BOARDS = 32
        const val MAX_POSTS = 500
        private val ID = Regex("[0-9a-f]{16}")

        /**
         * Boards from [save]'s form, each board's posts read through [postsOf] (null when its file is missing or damaged:
         * the board is kept, its posts are counted in [Restored.lostBoards] for the SYSOP). Strict: a wrong form is null.
         * Names and texts are cleaned again, as when they were first stored.
         */
        fun restore(clock: () -> Long, saved: List<*>, postsOf: (String) -> List<*>?): Restored? = try {
            var lost = 0
            val lostIds = mutableListOf<String>()
            require(saved.size <= MAX_BOARDS)
            val store = BoardStore(clock)
            for (b in saved) {
                val m = b as Map<*, *>
                val id = (m["id"] as String).also { require(it.matches(ID)) }
                val name = CallFrame.cleanName(m["name"] as String).also { require(it.isNotEmpty()) }
                val members = (m["members"] as List<*>).map { (it as String).also { f -> require(f.matches(Regex("[0-9a-f]{64}"))) } }.toSet()
                store.boards[id] = Board(id, name, m["private"] as Boolean, members)
                // One board's posts are read on their own: a damaged file loses that board's posts, never the others.
                val list = try {
                    ArrayDeque((postsOf(id) ?: throw IllegalStateException("missing")).map { p ->
                        val q = p as Map<*, *>
                        Post((q["id"] as String).also { require(it.matches(ID)) }, CallFrame.cleanName(q["fromName"] as String),
                            q["fromKey"] as String, SessionProtocol.cleanText(q["text"] as String) ?: throw IllegalArgumentException("text"),
                            q["at"] as Long)
                    })
                } catch (_: RuntimeException) {
                    lost++
                    lostIds += id
                    ArrayDeque()
                }
                while (list.size > MAX_POSTS) list.removeFirst()
                store.posts[id] = list
            }
            require(store.boards.size <= MAX_BOARDS)
            Restored(store, lost, lostIds)
        } catch (_: RuntimeException) {
            null
        }
    }

    class Restored(val boards: BoardStore, val lostBoards: Int, internal val lostIds: List<String> = emptyList())
}
