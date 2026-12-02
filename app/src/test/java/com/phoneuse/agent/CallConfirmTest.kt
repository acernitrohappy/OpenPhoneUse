package com.phoneuse.agent

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import com.phoneuse.phone.CallSource
import com.phoneuse.phone.CallTool
import com.phoneuse.phone.Contact
import com.phoneuse.phone.ContactsSource
import com.phoneuse.phone.ContactsTool
import com.phoneuse.phone.Recipient
import com.phoneuse.phone.RecipientResolver
import com.phoneuse.risk.RiskCategory
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.ui.chat.confirmCopy
import com.phoneuse.voice.ConfirmSpeech
import com.phoneuse.voice.SpeechLang
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * K09-1: a call the user asked for in their own words ("Позвони маме") still asks first, on a card (and by voice) that
 * names the contact and the number; with two contacts of a similar name nothing is dialled and nothing is chosen: the
 * model gets both, with their numbers, and is told to ask the user.
 */
class CallConfirmTest {
    private var book = listOf(Contact("Мама", listOf("+359 888 123 456"), emptyList()))
    private val contacts = object : ContactsSource {
        override fun hasPermission() = true
        override fun search(name: String, limit: Int) = book.filter { name.lowercase() in it.name.lowercase() }.take(limit)
    }
    private val dialled = mutableListOf<String>()
    private var onCall = false
    private val phoneCalls = object : CallSource {
        override fun canCall() = true
        override fun call(number: String): Boolean {
            dialled += number
            onCall = true
            return true
        }
        override fun inCall() = onCall
    }
    private val gate = FakeUserGate()

    private fun said(text: String): ToolExecutor = ToolExecutor(
        FakeDeviceController(listOf(ScreenSnapshot("com.app", 1080, 2400, emptyList()))),
        gate,
        phone = PhoneAccess(null, null, null, contacts = ContactsTool(contacts), calls = CallTool(phoneCalls, RecipientResolver(contacts), {})),
    ).also { it.userSaid(text) }

    private fun ToolExecutor.call(to: String) = runBlocking { execute(InputItem.FunctionCall("c", "call", """{"to":"$to"}"""), null) }

    private val before = Lang.current

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
    }

    @Test fun aCallTheUserAskedForAsksWithTheNameAndTheNumber() {
        Lang.choose(AppLanguage.RUSSIAN)
        val ex = said("Позвони маме")
        gate.confirmResult = false
        assertTrue(ex.call("Мама").output.startsWith("CANCELLED"))
        assertTrue(dialled.isEmpty())
        val expected = CallTool.confirmSummary(Recipient.Found("+359888123456", "Мама", "Мама"))
        // K20: a call is its own category, CALL (button only, never inline in a notification).
        assertEquals(listOf(RiskCategory.CALL to expected), gate.confirms)
        // What the card shows and what the voice says: the contact and the number.
        val card = confirmCopy(RiskCategory.CALL, expected)
        assertEquals("Позвонить: Мама?", card.question)
        assertEquals(listOf("+359888123456"), card.details)
        assertEquals(
            "Позвонить. Кому: Мама (+3 5 9 8 8 8 1 2 3 4 5 6). Это подтверждается только кнопкой на экране. Чтобы отменить, скажите нет или стоп.",
            ConfirmSpeech.prompt(RiskCategory.CALL, expected, SpeechLang.RU),
        )
        // "Да" places it, to that number.
        gate.confirmResult = true
        val r = ex.call("Мама")
        assertTrue(r.output, r.output.startsWith("OK") && "Мама (+359888123456)" in r.output)
        assertEquals(listOf("+359888123456"), dialled)
        assertEquals(2, gate.confirms.size)
    }

    @Test fun theWordsThatUsedToSkipTheCardNoLongerDo() {
        // Before K09 "Call Mom" (the user's own words naming the contact) placed the call without a card.
        book = listOf(Contact("Mom", listOf("+359 888 123 456"), emptyList()))
        val ex = said("Call Mom please")
        assertTrue(ex.userAskedCall(listOf("Mom"), "+359888123456"))
        gate.confirmResult = false
        assertTrue(ex.call("Mom").output.startsWith("CANCELLED"))
        assertEquals(listOf(RiskCategory.CALL to CallTool.confirmSummary(Recipient.Found("+359888123456", "Mom", "Mom"))), gate.confirms)
        assertTrue(dialled.isEmpty())
    }

    @Test fun aCallByNumberTheUserTypedAsksToo() {
        val ex = said("Позвони на +359 888 123 456")
        gate.confirmResult = false
        assertTrue(ex.call("+359888123456").output.startsWith("CANCELLED"))
        assertEquals(listOf(RiskCategory.CALL to CallTool.confirmSummary(Recipient.Found("+359888123456"))), gate.confirms)
        assertTrue(dialled.isEmpty())
    }

    @Test fun twoContactsWithASimilarNameAreListedNotCalled() {
        book = listOf(
            Contact("Мама Оля", listOf("+359 888 111 111"), emptyList()),
            Contact("Мама Лена", listOf("+359 888 222 222"), emptyList()),
        )
        val ex = said("Позвони маме")
        val r = ex.call("Мама")
        // A question, not a call: both names with their numbers, and the model is told to ask (ask_user).
        assertTrue(r.output, "Мама Оля: +359888111111" in r.output && "Мама Лена: +359888222222" in r.output)
        assertTrue(r.output, "ask_user" in r.output)
        assertTrue("no card for a guess", gate.confirms.isEmpty())
        assertTrue(dialled.isEmpty())
        // Once the user has picked one, the call by its number gets the card like any other.
        gate.confirmResult = false
        assertTrue(ex.call("+359888222222").output.startsWith("CANCELLED"))
        assertEquals(listOf(RiskCategory.CALL to CallTool.confirmSummary(Recipient.Found("+359888222222"))), gate.confirms)
        assertTrue(dialled.isEmpty())
    }

    @Test fun oneContactWithTwoNumbersIsAskedAboutToo() {
        book = listOf(Contact("Мама", listOf("+359 888 111 111", "+359 2 555 0000"), emptyList()))
        val r = said("Позвони маме").call("Мама")
        assertTrue(r.output, "+359888111111" in r.output && "+35925550000" in r.output && "ask_user" in r.output)
        assertTrue(gate.confirms.isEmpty())
        assertTrue(dialled.isEmpty())
    }
}
