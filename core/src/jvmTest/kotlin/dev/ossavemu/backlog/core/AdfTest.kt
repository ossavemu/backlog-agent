package dev.ossavemu.backlog.core

import kotlin.test.Test
import kotlin.test.assertEquals

class AdfTest {
    private fun parse(json: String) = AppJson.decodeFromString(AdfNode.serializer(), json)

    @Test
    fun rendersParagraphsListsMentionsAndLinks() {
        val doc = parse(
            """
            {"type":"doc","version":1,"content":[
              {"type":"heading","attrs":{"level":2},"content":[{"type":"text","text":"Historia"}]},
              {"type":"paragraph","content":[
                {"type":"text","text":"Como médico, quiero ","marks":[{"type":"strong"}]},
                {"type":"text","text":"exportar la nota"},
                {"type":"hardBreak"},
                {"type":"text","text":"para "},{"type":"mention","attrs":{"id":"x1","text":"@Ana Prueba"}},
                {"type":"emoji","attrs":{"shortName":":tada:","text":"!"}}
              ]},
              {"type":"bulletList","content":[
                {"type":"listItem","content":[{"type":"paragraph","content":[{"type":"text","text":"Criterio uno"}]},
                  {"type":"bulletList","content":[{"type":"listItem","content":[{"type":"paragraph","content":[{"type":"text","text":"detalle"}]}]}]}]},
                {"type":"listItem","content":[{"type":"paragraph","content":[{"type":"text","text":"Ver "},{"type":"inlineCard","attrs":{"url":"https://example.com/x"}}]}]}
              ]},
              {"type":"orderedList","attrs":{"order":3},"content":[
                {"type":"listItem","content":[{"type":"paragraph","content":[{"type":"text","text":"tres"}]}]},
                {"type":"listItem","content":[{"type":"paragraph","content":[{"type":"text","text":"cuatro"}]}]}
              ]},
              {"type":"mediaSingle","attrs":{"layout":"center","width":50},"content":[{"type":"media","attrs":{"id":"m","type":"file"}}]},
              {"type":"table","content":[
                {"type":"tableRow","content":[
                  {"type":"tableHeader","content":[{"type":"paragraph","content":[{"type":"text","text":"Campo"}]}]},
                  {"type":"tableHeader","content":[{"type":"paragraph","content":[{"type":"text","text":"Valor"}]}]}]},
                {"type":"tableRow","content":[
                  {"type":"tableCell","content":[{"type":"paragraph","content":[{"type":"text","text":"plan"}]}]},
                  {"type":"tableCell","content":[{"type":"paragraph","content":[{"type":"text","text":"Free"}]}]}]}
              ]}
            ]}
            """.trimIndent(),
        )
        assertEquals(
            """
            Historia

            Como médico, quiero exportar la nota
            para @Ana Prueba!

            • Criterio uno
              • detalle
            • Ver https://example.com/x

            3. tres
            4. cuatro

            Campo | Valor
            plan | Free
            """.trimIndent(),
            doc.toPlainText(),
        )
    }

    @Test
    fun tasksQuotesAndRules() {
        val doc = parse(
            """
            {"type":"doc","version":1,"content":[
              {"type":"taskList","attrs":{"localId":"t"},"content":[
                {"type":"taskItem","attrs":{"localId":"a","state":"DONE"},"content":[{"type":"text","text":"hecho"}]},
                {"type":"taskItem","attrs":{"localId":"b","state":"TODO"},"content":[{"type":"text","text":"pendiente"}]}]},
              {"type":"rule"},
              {"type":"blockquote","content":[{"type":"paragraph","content":[{"type":"text","text":"cita"}]}]},
              {"type":"codeBlock","attrs":{"language":"kotlin"},"content":[{"type":"text","text":"val x = 1"}]}
            ]}
            """.trimIndent(),
        )
        assertEquals("[x] hecho\n[ ] pendiente\n\n---\n\n> cita\n\nval x = 1", doc.toPlainText())
    }

    @Test
    fun embeddedImagesLeaveAMarkerWithTheirName() {
        val doc = parse(
            """
            {"type":"doc","version":1,"content":[
              {"type":"paragraph","content":[{"type":"text","text":"Así se ve:"}]},
              {"type":"mediaSingle","attrs":{"layout":"center"},"content":[{"type":"media","attrs":{"id":"u1","type":"file","collection":"","alt":"pantalla.png"}}]}
            ]}
            """.trimIndent(),
        )
        assertEquals("Así se ve:\n\n[imagen: pantalla.png]", doc.toPlainText())
    }

    @Test
    fun emptyDocumentIsBlank() {
        assertEquals("", parse("""{"type":"doc","version":1,"content":[]}""").toPlainText())
    }
}
