package com.oneofficeautomation.conversation;

import java.util.*;

/**
 * What One Chat says, in the languages of the console (English, German, French, Spanish, Japanese). The language is the
 * person's console language, kept with the chat, so updates that arrive later (a run finished, an approval decided)
 * speak it too. Agent names, input values and texts written by agent authors (their prompts) are shown as written.
 * Each {} is filled in order.
 */
public final class Messages {
    private Messages() {}

    public static final List<String> LANGUAGES = List.of("en", "de", "fr", "es", "ja");

    /** A supported language from a code such as de or de-DE; English otherwise. */
    public static String language(String code) {
        if (code == null || code.length() < 2) return "en";
        String l = code.substring(0, 2).toLowerCase(Locale.ROOT);
        return LANGUAGES.contains(l) ? l : "en";
    }

    /** The language's own name, for telling a model which language to answer in. */
    static String name(String lang) {
        return switch (language(lang)) { case "de" -> "German"; case "fr" -> "French"; case "es" -> "Spanish"; case "ja" -> "Japanese"; default -> "English"; };
    }

    public static String t(String lang, String key, Object... args) {
        Map<String, String> table = TEXTS.get(language(lang));
        String pattern = table.getOrDefault(key, TEXTS.get("en").get(key));
        if (pattern == null) throw new IllegalArgumentException("No chat text " + key);
        StringBuilder out = new StringBuilder();
        int from = 0, i = 0;
        for (int at = pattern.indexOf("{}"); at >= 0; at = pattern.indexOf("{}", from)) {
            out.append(pattern, from, at).append(i < args.length ? String.valueOf(args[i++]) : "");
            from = at + 2;
        }
        return out.append(pattern.substring(from)).toString();
    }

    /** Every key in every language: the same {} count as English (checked by MessagesTest). */
    static Map<String, Map<String, String>> all() { return TEXTS; }

    private static final Map<String, Map<String, String>> TEXTS = new LinkedHashMap<>();

    private static void put(String key, String en, String de, String fr, String es, String ja) {
        TEXTS.computeIfAbsent("en", k -> new LinkedHashMap<>()).put(key, en);
        TEXTS.computeIfAbsent("de", k -> new LinkedHashMap<>()).put(key, de);
        TEXTS.computeIfAbsent("fr", k -> new LinkedHashMap<>()).put(key, fr);
        TEXTS.computeIfAbsent("es", k -> new LinkedHashMap<>()).put(key, es);
        TEXTS.computeIfAbsent("ja", k -> new LinkedHashMap<>()).put(key, ja);
    }

    static {
        put("summary", "I'll run {}.", "Ich führe {} aus.", "Je vais exécuter {}.", "Voy a ejecutar {}.", "{} を実行します。");
        put("summary_with", "I'll run {} with {}.", "Ich führe {} aus mit {}.", "Je vais exécuter {} avec {}.", "Voy a ejecutar {} con {}.",
                "{} を次の内容で実行します: {}。");
        put("confirm", "Shall I go ahead? (yes/no)", "Soll ich fortfahren? (ja/nein)", "Je continue ? (oui/non)", "¿Continúo? (sí/no)",
                "実行してよろしいですか？ (はい/いいえ)");
        put("confirm_r3", "This is a high-impact (R3) agent: after your yes, someone other than you must approve it in the Task inbox before it runs.\nShall I ask for approval? (yes/no)",
                "Dies ist ein Agent mit hoher Tragweite (R3): Nach Ihrem Ja muss eine andere Person ihn im Aufgabeneingang freigeben, bevor er läuft.\nSoll ich die Freigabe anfordern? (ja/nein)",
                "Cet agent a un fort impact (R3) : après votre oui, une autre personne doit l'approuver dans la boîte de tâches avant son exécution.\nJe demande l'approbation ? (oui/non)",
                "Este agente es de alto impacto (R3): tras su sí, otra persona debe aprobarlo en la bandeja de tareas antes de ejecutarlo.\n¿Solicito la aprobación? (sí/no)",
                "これは影響の大きい (R3) エージェントです。あなたの承認の後、実行前に別の人がタスク受信箱で承認する必要があります。\n承認を依頼しますか？ (はい/いいえ)");
        put("declined", "OK, I won't run {}.", "In Ordnung, ich führe {} nicht aus.", "D'accord, je n'exécute pas {}.", "De acuerdo, no ejecutaré {}.",
                "了解しました。{} は実行しません。");
        put("expired", "That confirmation expired. Ask again and I'll prepare it afresh.",
                "Diese Bestätigung ist abgelaufen. Fragen Sie erneut, dann bereite ich sie neu vor.",
                "Cette confirmation a expiré. Redemandez et je la préparerai à nouveau.",
                "Esa confirmación caducó. Vuelva a pedirlo y la prepararé de nuevo.",
                "この確認は期限切れです。もう一度依頼していただければ、改めて準備します。");
        put("no_longer", "You can no longer run {}.", "Sie dürfen {} nicht mehr ausführen.", "Vous ne pouvez plus exécuter {}.", "Ya no puede ejecutar {}.",
                "{} を実行する権限がなくなりました。");
        put("not_available", "That agent is not available to you in chat.", "Dieser Agent steht Ihnen im Chat nicht zur Verfügung.",
                "Cet agent ne vous est pas proposé dans le chat.", "Ese agente no está disponible para usted en el chat.",
                "そのエージェントはチャットでは利用できません。");
        put("started", "Started {} (run {}). I'll tell you here when it finishes.",
                "{} wurde gestartet (Lauf {}). Ich sage Ihnen hier Bescheid, wenn er fertig ist.",
                "{} a démarré (exécution {}). Je vous préviens ici quand elle se termine.",
                "{} se ha iniciado (ejecución {}). Le avisaré aquí cuando termine.",
                "{} を開始しました (実行 {})。終了したらここでお知らせします。");
        put("awaiting", "I've asked for approval (task {}). {} runs once someone other than you approves it in the Task inbox; I'll tell you here.",
                "Ich habe die Freigabe angefordert (Aufgabe {}). {} läuft, sobald eine andere Person sie im Aufgabeneingang freigibt; ich sage Ihnen hier Bescheid.",
                "J'ai demandé l'approbation (tâche {}). {} s'exécutera dès qu'une autre personne l'approuvera dans la boîte de tâches ; je vous préviendrai ici.",
                "He solicitado la aprobación (tarea {}). {} se ejecutará cuando otra persona la apruebe en la bandeja de tareas; le avisaré aquí.",
                "承認を依頼しました (タスク {})。別の人がタスク受信箱で承認すると {} が実行されます。ここでお知らせします。");
        put("no_runner", "No runner is online to run {} right now. Try again later.",
                "Gerade ist kein Runner online, um {} auszuführen. Versuchen Sie es später erneut.",
                "Aucun runner n'est en ligne pour exécuter {} pour le moment. Réessayez plus tard.",
                "Ahora no hay ningún runner en línea para ejecutar {}. Inténtelo más tarde.",
                "現在 {} を実行できるランナーがオンラインではありません。後でもう一度お試しください。");
        put("not_started", "The Command Center did not start {}: {}", "Das Command Center hat {} nicht gestartet: {}",
                "Le Command Center n'a pas démarré {} : {}", "El Command Center no inició {}: {}", "Command Center は {} を開始しませんでした: {}");
        put("no_runs", "You have no runs yet.", "Sie haben noch keine Läufe.", "Vous n'avez encore aucune exécution.", "Todavía no tiene ejecuciones.",
                "まだ実行はありません。");
        put("recent_runs", "Your recent runs:", "Ihre letzten Läufe:", "Vos exécutions récentes :", "Sus ejecuciones recientes:", "最近の実行:");
        put("failed_runs", "Your latest failed runs (ask why one failed with its button):", "Ihre letzten fehlgeschlagenen Läufe (fragen Sie mit der Schaltfläche, warum einer fehlschlug):",
                "Vos dernières exécutions en échec (demandez pourquoi l'une a échoué avec son bouton) :", "Sus últimas ejecuciones fallidas (pregunte por qué falló una con su botón):",
                "最近失敗した実行 (ボタンで失敗の理由を確認できます):");
        put("no_failed_runs", "None of your recent runs failed.", "Keiner Ihrer letzten Läufe ist fehlgeschlagen.", "Aucune de vos exécutions récentes n'a échoué.",
                "Ninguna de sus ejecuciones recientes ha fallado.", "最近の実行で失敗したものはありません。");
        put("why_failed_button", "Why did it fail?", "Warum ist er fehlgeschlagen?", "Pourquoi a-t-elle échoué ?", "¿Por qué falló?", "失敗した理由");
        put("not_understood", "Sorry, I didn't understand that. Ask for an agent by its name, or ask \"what are my runs?\".",
                "Das habe ich leider nicht verstanden. Fragen Sie nach einem Agenten über seinen Namen oder fragen Sie „what are my runs?“.",
                "Désolé, je n'ai pas compris. Demandez un agent par son nom, ou demandez « what are my runs? ».",
                "Lo siento, no lo he entendido. Pida un agente por su nombre o pregunte «what are my runs?».",
                "すみません、理解できませんでした。エージェントを名前で指定するか、「what are my runs?」と聞いてください。");
        put("not_understood_example", "Sorry, I didn't understand that. Ask for an agent by its name, for example \"{}\", or ask \"what are my runs?\".",
                "Das habe ich leider nicht verstanden. Fragen Sie nach einem Agenten über seinen Namen, zum Beispiel „{}“, oder fragen Sie „what are my runs?“.",
                "Désolé, je n'ai pas compris. Demandez un agent par son nom, par exemple « {} », ou demandez « what are my runs? ».",
                "Lo siento, no lo he entendido. Pida un agente por su nombre, por ejemplo «{}», o pregunte «what are my runs?».",
                "すみません、理解できませんでした。エージェントを名前で指定するか (例:「{}」)、「what are my runs?」と聞いてください。");
        put("model_failed", "I couldn't get an answer from the AI model ({}). Try again, or ask for an agent by its name.",
                "Ich habe keine Antwort vom KI-Modell erhalten ({}). Versuchen Sie es erneut oder fragen Sie nach einem Agenten über seinen Namen.",
                "Je n'ai pas obtenu de réponse du modèle d'IA ({}). Réessayez, ou demandez un agent par son nom.",
                "No he obtenido respuesta del modelo de IA ({}). Inténtelo de nuevo o pida un agente por su nombre.",
                "AI モデルから回答を得られませんでした ({})。もう一度試すか、エージェントを名前で指定してください。");
        put("run_success", "{} (run {}) finished.", "{} (Lauf {}) ist fertig.", "{} (exécution {}) est terminé.", "{} (ejecución {}) ha terminado.",
                "{} (実行 {}) が完了しました。");
        put("run_results", "{} (run {}) finished. Results: {}.", "{} (Lauf {}) ist fertig. Ergebnisse: {}.", "{} (exécution {}) est terminé. Résultats : {}.",
                "{} (ejecución {}) ha terminado. Resultados: {}.", "{} (実行 {}) が完了しました。結果: {}。");
        put("run_stopped", "{} (run {}) was stopped.", "{} (Lauf {}) wurde gestoppt.", "{} (exécution {}) a été arrêté.", "{} (ejecución {}) se detuvo.",
                "{} (実行 {}) は停止されました。");
        put("run_failed", "{} (run {}) failed.", "{} (Lauf {}) ist fehlgeschlagen.", "{} (exécution {}) a échoué.", "{} (ejecución {}) ha fallado.",
                "{} (実行 {}) は失敗しました。");
        put("run_failed_reason", "{} (run {}) failed: {}", "{} (Lauf {}) ist fehlgeschlagen: {}", "{} (exécution {}) a échoué : {}",
                "{} (ejecución {}) ha fallado: {}", "{} (実行 {}) は失敗しました: {}");
        put("approved_started", "{} approved {}; it started as run {}.", "{} hat {} freigegeben; es läuft als Lauf {}.",
                "{} a approuvé {} ; l'exécution {} a démarré.", "{} aprobó {}; se inició la ejecución {}.", "{} が {} を承認しました。実行 {} として開始しました。");
        put("approved_not_started", "{} approved {}, but it did not start: {}", "{} hat {} freigegeben, aber es ist nicht gestartet: {}",
                "{} a approuvé {}, mais l'exécution n'a pas démarré : {}", "{} aprobó {}, pero no se inició: {}", "{} が {} を承認しましたが、開始されませんでした: {}");
        put("approved_no_account", "{} approved {}, but {} no longer has an account, so it did not start.",
                "{} hat {} freigegeben, aber {} hat kein Konto mehr; es wurde nicht gestartet.",
                "{} a approuvé {}, mais {} n'a plus de compte ; l'exécution n'a pas démarré.",
                "{} aprobó {}, pero {} ya no tiene cuenta, así que no se inició.",
                "{} が {} を承認しましたが、{} のアカウントがもうないため開始されませんでした。");
        put("requester_cannot", "{} can no longer run {}.", "{} darf {} nicht mehr ausführen.", "{} ne peut plus exécuter {}.", "{} ya no puede ejecutar {}.",
                "{} は {} を実行できなくなりました。");
        put("rejected", "{} rejected {}.", "{} hat {} abgelehnt.", "{} a refusé {}.", "{} rechazó {}.", "{} が {} を却下しました。");
        put("rejected_comment", "{} rejected {}: {}", "{} hat {} abgelehnt: {}", "{} a refusé {} : {}", "{} rechazó {}: {}", "{} が {} を却下しました: {}");
        put("notice_approved", "Approved: {}", "Freigegeben: {}", "Approuvé : {}", "Aprobado: {}", "承認済み: {}");
        put("notice_rejected", "Rejected: {}", "Abgelehnt: {}", "Refusé : {}", "Rechazado: {}", "却下: {}");
        put("did_you_mean", "Did you mean {} or {}?", "Meinten Sie {} oder {}?", "Vouliez-vous dire {} ou {} ?", "¿Se refiere a {} o a {}?",
                "{} と {} のどちらですか？");
        put("dropped", "OK, I've dropped that request.", "In Ordnung, ich habe diese Anfrage verworfen.", "D'accord, j'ai abandonné cette demande.",
                "De acuerdo, he descartado esa solicitud.", "了解しました。その依頼は取り消しました。");
        put("could_not_read", "Sorry, I couldn't read that. {}", "Das konnte ich leider nicht lesen. {}", "Désolé, je n'ai pas pu lire cela. {}",
                "Lo siento, no he podido leer eso. {}", "すみません、読み取れませんでした。{}");
        put("what_for", "What should I use for {}?", "Was soll ich für {} verwenden?", "Que dois-je utiliser pour {} ?", "¿Qué debo usar para {}?",
                "{} には何を使いますか？");

        // tools and permissions, and administration tools (S3, 20 Nov 2026)
        put("summary_tool", "I'll do this: {}.", "Ich mache Folgendes: {}.", "Je vais faire ceci : {}.", "Voy a hacer esto: {}.", "次を実行します: {}。");
        put("summary_tool_with", "I'll do this: {} ({}).", "Ich mache Folgendes: {} ({}).", "Je vais faire ceci : {} ({}).", "Voy a hacer esto: {} ({}).",
                "次を実行します: {}（{}）。");
        put("asked_policy", "Asked first: {} is set to Ask first.", "Rückfrage, weil {} auf „Erst fragen“ eingestellt ist.",
                "Je demande d'abord : {} est réglé sur « Demander d'abord ».", "Pregunto primero: {} está configurado como «Preguntar primero».",
                "確認します: {} は「先に確認」に設定されています。");
        put("asked_person", "Asked first: you asked me to confirm before anything runs or changes.",
                "Rückfrage, weil Sie vor jeder Ausführung oder Änderung gefragt werden möchten.",
                "Je demande d'abord : vous avez demandé une confirmation avant toute exécution ou modification.",
                "Pregunto primero: pidió confirmar antes de ejecutar o cambiar algo.", "確認します: 実行や変更の前に確認するよう設定されています。");
        put("confirm_r3_change", "This is a high-impact (R3) change: after your yes, someone other than you must approve it in the Task inbox before it happens.\nShall I ask for approval? (yes/no)",
                "Dies ist eine Änderung mit hoher Tragweite (R3): Nach Ihrem Ja muss eine andere Person sie im Aufgabeneingang freigeben, bevor sie ausgeführt wird.\nSoll ich die Freigabe anfordern? (ja/nein)",
                "Cette modification a un fort impact (R3) : après votre oui, une autre personne doit l'approuver dans la boîte de tâches avant qu'elle ait lieu.\nJe demande l'approbation ? (oui/non)",
                "Este cambio es de alto impacto (R3): tras su sí, otra persona debe aprobarlo en la bandeja de tareas antes de que se haga.\n¿Solicito la aprobación? (sí/no)",
                "これは影響の大きい (R3) 変更です。あなたの承認の後、実行前に別の人がタスク受信箱で承認する必要があります。\n承認を依頼しますか？ (はい/いいえ)");
        put("tool_refused", "I couldn't do {}: {}", "{} war nicht möglich: {}", "Je n'ai pas pu faire {} : {}", "No pude hacer {}: {}", "{} を実行できませんでした: {}");
        put("approved_done", "{} approved {}: {}", "{} hat {} genehmigt: {}", "{} a approuvé {} : {}", "{} aprobó {}: {}", "{} が {} を承認しました: {}");
        put("group_read", "Read runs and tasks", "Läufe und Aufgaben lesen", "Lire les exécutions et les tâches", "Leer ejecuciones y tareas", "実行とタスクの参照");
        put("group_agents", "Run agents", "Agenten ausführen", "Exécuter des agents", "Ejecutar agentes", "エージェントの実行");
        put("group_admin_read", "Administration: look up", "Verwaltung: nachschlagen", "Administration : consulter", "Administración: consultar", "管理: 参照");
        put("group_admin_change", "Administration: changes", "Verwaltung: Änderungen", "Administration : modifications", "Administración: cambios", "管理: 変更");
        put("remembered", "I'll remember that: {}", "Ich merke mir: {}", "Je retiens : {}", "Lo recordaré: {}", "覚えました: {}");
        put("group_admin_high", "Administration: high impact", "Verwaltung: weitreichend", "Administration : fort impact", "Administración: alto impacto", "管理: 影響大");
        // run review C3: a yes binds to the card it answers
        put("card_stale", "That card is no longer the question waiting for your answer, so I did nothing. Answer the latest card, or ask again.",
                "Diese Karte ist nicht mehr die offene Frage, daher habe ich nichts getan. Beantworten Sie die neueste Karte oder fragen Sie erneut.",
                "Cette carte n'est plus la question en attente, je n'ai donc rien fait. Répondez à la dernière carte ou redemandez.",
                "Esa tarjeta ya no es la pregunta pendiente, así que no hice nada. Responda a la última tarjeta o vuelva a pedirlo.",
                "そのカードは現在の確認ではないため、何もしていません。最新のカードに答えるか、もう一度依頼してください。");
        put("card_ended", "That question has ended, so I did nothing. Ask again and I'll prepare it afresh.",
                "Diese Frage ist beendet, daher habe ich nichts getan. Fragen Sie erneut, dann bereite ich sie neu vor.",
                "Cette question est terminée, je n'ai donc rien fait. Redemandez et je la préparerai à nouveau.",
                "Esa pregunta terminó, así que no hice nada. Vuelva a pedirlo y la prepararé de nuevo.",
                "その確認は終了しているため、何もしていません。もう一度依頼してください。");
        put("confirm_use_card", "Something else happened since I asked about {}, so a typed yes is not enough. Use the buttons on its card, or ask again.",
                "Seit meiner Frage zu {} ist etwas anderes passiert, ein getipptes Ja reicht daher nicht. Nutzen Sie die Schaltflächen der Karte oder fragen Sie erneut.",
                "Autre chose s'est produit depuis ma question sur {}, un oui tapé ne suffit donc pas. Utilisez les boutons de sa carte ou redemandez.",
                "Pasó algo más desde que pregunté por {}, así que un sí escrito no basta. Use los botones de su tarjeta o vuelva a pedirlo.",
                "{} について確認した後に別の操作があったため、入力された「はい」では実行しません。カードのボタンを使うか、もう一度依頼してください。");
    }
}
