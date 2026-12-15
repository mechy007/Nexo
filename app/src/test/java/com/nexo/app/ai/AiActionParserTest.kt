package com.nexo.app.ai

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class AiActionParserTest {

    @Test
    fun `parses valid JSON say action`() {
        val action = parseLlmAction("""{"action":"say","text":"hello world"}""")
        assertThat(action).isInstanceOf(LlmAction.Say::class.java)
        assertThat((action as LlmAction.Say).text).isEqualTo("hello world")
    }

    @Test
    fun `parses valid JSON walk_to action`() {
        val action = parseLlmAction("""{"action":"walk_to","x":10.5,"y":64.0,"z":-12.25}""")
        assertThat(action).isInstanceOf(LlmAction.WalkTo::class.java)
        val w = action as LlmAction.WalkTo
        assertThat(w.x).isEqualTo(10.5f)
        assertThat(w.y).isEqualTo(64.0f)
        assertThat(w.z).isEqualTo(-12.25f)
    }

    @Test
    fun `parses valid JSON follow action`() {
        val action = parseLlmAction("""{"action":"follow","name":"Notch"}""")
        assertThat(action).isInstanceOf(LlmAction.Follow::class.java)
        assertThat((action as LlmAction.Follow).name).isEqualTo("Notch")
    }

    @Test
    fun `parses valid JSON look_at action`() {
        val action = parseLlmAction("""{"action":"look_at","x":1,"y":2,"z":3}""")
        assertThat(action).isInstanceOf(LlmAction.LookAt::class.java)
    }

    @Test
    fun `parses valid JSON jump action`() {
        assertThat(parseLlmAction("""{"action":"jump"}""")).isInstanceOf(LlmAction.Jump::class.java)
    }

    @Test
    fun `parses valid JSON interact action`() {
        val action = parseLlmAction("""{"action":"interact","entity_id":42}""")
        assertThat(action).isInstanceOf(LlmAction.Interact::class.java)
        assertThat((action as LlmAction.Interact).entityId).isEqualTo(42L)
    }

    @Test
    fun `parses valid JSON attack action`() {
        val action = parseLlmAction("""{"action":"attack","entity_id":7}""")
        assertThat(action).isInstanceOf(LlmAction.Attack::class.java)
        assertThat((action as LlmAction.Attack).entityId).isEqualTo(7L)
    }

    @Test
    fun `parses valid JSON idle action`() {
        assertThat(parseLlmAction("""{"action":"idle"}""")).isInstanceOf(LlmAction.Idle::class.java)
    }

    @Test
    fun `parses markdown-fenced JSON`() {
        val action = parseLlmAction("""
            Here is the action:
            ```json
            {"action":"say","text":"hi from fence"}
            ```
            """.trimIndent())
        assertThat(action).isInstanceOf(LlmAction.Say::class.java)
        assertThat((action as LlmAction.Say).text).isEqualTo("hi from fence")
    }

    @Test
    fun `parses markdown-fenced JSON without json tag`() {
        val action = parseLlmAction("""
            ```
            {"action":"jump"}
            ```
            """.trimIndent())
        assertThat(action).isInstanceOf(LlmAction.Jump::class.java)
    }

    @Test
    fun `invalid JSON falls back to idle`() {
        assertThat(parseLlmAction("not json at all")).isInstanceOf(LlmAction.Idle::class.java)
        assertThat(parseLlmAction("""{"action":"unknown"}""")).isInstanceOf(LlmAction.Idle::class.java)
        assertThat(parseLlmAction("")).isInstanceOf(LlmAction.Idle::class.java)
        assertThat(parseLlmAction("""{"broken": """)).isInstanceOf(LlmAction.Idle::class.java)
    }

    @Test
    fun `extracts JSON embedded in prose`() {
        val action = parseLlmAction("The bot should say: {\"action\":\"say\",\"text\":\"embedded\"} now.")
        assertThat(action).isInstanceOf(LlmAction.Say::class.java)
        assertThat((action as LlmAction.Say).text).isEqualTo("embedded")
    }
}
