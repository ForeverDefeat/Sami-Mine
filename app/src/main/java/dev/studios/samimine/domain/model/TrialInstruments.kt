package dev.studios.samimine.domain.model

/** Trial forms, never evidence of clinical approval or validation in Peruvian miners. */
object TrialInstruments {
    const val NOTICE = "Versión de prueba. El contenido puede ser adaptado por el personal de salud. No determina diagnóstico ni aptitud laboral."
    private val kssLabels = listOf("Extremadamente alerta", "Muy alerta", "Alerta", "Más o menos alerta",
        "Ni alerta ni somnoliento", "Algunos signos de somnolencia", "Somnoliento, sin esfuerzo para mantenerme despierto",
        "Somnoliento, con algún esfuerzo para mantenerme despierto", "Muy somnoliento, gran esfuerzo para mantenerme despierto, luchando contra el sueño")
    private val chalderItems = listOf(
        "¿Tiene problemas de cansancio?", "¿Necesita descansar más?", "¿Se siente somnoliento/a?",
        "¿Tiene problemas al comenzar a hacer las cosas?",
        "¿Empieza las cosas sin dificultad, pero se empieza a sentir débil a medida que las hace?",
        "¿Está perdiendo energía?", "¿Tiene menos fuerza muscular?", "¿Siente debilidad?",
        "¿Tiene dificultad para concentrarse?", "¿Le cuesta pensar?", "¿Tiene lapsus cuando habla?",
        "¿Tiene dificultad para encontrar la palabra adecuada?", "¿Qué tal es su memoria?",
        "¿Ha perdido interés en las cosas que antes le gustaban?",
    )
    val definitions = listOf(
        InstrumentDefinition(InstrumentId.KSS, "trial-kss-r0", "es",
            "Selecciona una sola opción que describa tu somnolencia durante los cinco minutos inmediatamente anteriores. Puedes omitir la respuesta.",
            "Los cinco minutos anteriores", listOf(InstrumentQuestion("kss", "¿Qué nivel de somnolencia has sentido?",
                kssLabels.mapIndexed { index, label -> AnswerOption("${index + 1}", "${index + 1} · $label", index + 1) })),
            false, null, null, trial = true,
            sourceReference = "Adaptación de prueba de KSS; Åkerstedt y Gillberg (1990); Laverde-López et al. (2022). https://doi.org/10.5935/1984-0063.20220006 . Redacción de interfaz propia; no se presenta como versión es-CO o es-PE validada."),
        InstrumentDefinition(InstrumentId.CHALDER, "trial-chalder-r0", "es-ES",
            "Responde acerca de tu funcionamiento físico y mental desde hace unos 15 días hasta hoy, considerando la mañana y la noche. Selecciona una opción por pregunta y revisa que todas tengan respuesta.",
            "Los últimos 15 días · seguimiento retrospectivo", chalderItems.mapIndexed { index, text ->
                InstrumentQuestion("c${index + 1}", text,
                    listOf("Estoy mejor de lo habitual", "No estoy mejor", "Estoy peor de lo habitual", "Estoy mucho peor")
                        .mapIndexed { option, label -> AnswerOption("${option + 1}", label, option + 1) })
            }, false, null, null, trial = true,
            sourceReference = "Chalder et al. (1993); Hernández et al. (2000); Ceballos-Munuera et al. (2024), Apéndice B (14 ítems). https://doi.org/10.6018/analesps.570181 . © Editum, Universidad de Murcia. CC BY-SA 4.0 https://creativecommons.org/licenses/by-sa/4.0/ . Adaptación digital de instrucciones; respuestas por ítem, sin total. No equivale al modelo de 13 ítems ni a CFQ-11.")
    )

    fun validate(definitions: List<InstrumentDefinition>) {
        require(definitions.map { it.id }.toSet() == setOf(InstrumentId.KSS, InstrumentId.CHALDER) && definitions.size == 2)
        definitions.forEach { d ->
            require(d.trial && d.available && d.version.length in 1..100 && d.displayName.length in 1..100)
            require(d.instructions.length <= 3000 && d.recallPeriod.length <= 300 && d.sourceReference.length <= 3000)
            d.questions.forEach { q ->
                require(q.id.matches(Regex("[A-Za-z][A-Za-z0-9_-]{0,39}")) && q.text.length in 1..500)
                q.options.forEach { require(it.code.length in 1..40 && it.label.length in 1..300) }
            }
        }
    }
}
