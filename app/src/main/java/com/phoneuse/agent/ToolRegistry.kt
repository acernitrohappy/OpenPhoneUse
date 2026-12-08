package com.phoneuse.agent

/**
 * The agent's tool modules, in the order their tools appear in the model's tool list. That list is part of the
 * prompt and its cache (pinned by ToolSpecsPinTest), so reordering it costs every user a cold cache: add a new
 * module just above the connectors, which change per run anyway. A module that needs the phone itself takes
 * [ToolDeps.context], which is null in unit tests, e.g. `d.context?.let { DeviceInfoModule(BatteryProvider.of(it)) }`.
 */
internal object ToolRegistry {
    fun modules(d: ToolDeps): List<ToolModule> = modules(d, null)

    /**
     * [modelIsLocal] tells daily_digest whether this run's model is the on-phone one; null reads the provider chosen
     * in Settings at each call (see [com.phoneuse.digest.ModelLocality]).
     */
    fun modules(d: ToolDeps, modelIsLocal: (suspend () -> Boolean)?): List<ToolModule> {
        // K09: a call always asks on its card, which names the contact and the number, even when the user's own words
        // asked for it ("call Mom"): the contact is the phone's pick from the name. The word check stays in ToolDeps
        // (ToolExecutor.userAskedCall); passing it here as userAskedCall would let such a call go without the card again.
        val phone = PhoneModule(
            d.phone, d.device, d.confirming, d.runTainted, d.historyTainted,
            asks = d.gate, userAskedAlarm = d.userAskedAlarm, userAskedTimer = d.userAskedTimer,
        )
        return listOfNotNull(
            d.screen,
            FileModule(d.files, d.confirming),
            UserModule(d.gate),
            MemoryModule(d.memory, d.gate) { d.historyTainted || d.runTainted() },
            phone,
            RoutineModule(d.routines),
            // show_card measures a places card from this run's get_location fix.
            ReplyModule { phone.lastLocation },
            MessagingModule(d.messaging, d.gate, d.userFixedSend, d.userAskedDelete),
            PlanModule(),
            ControlsModule(d.phone?.controls),
            PeopleModule(d.phone?.callLog, d.phone?.contactAdder, d.gate, d.userGaveContact),
            // The evening report reads the phone's message journal, and only for the local model.
            d.context?.let { c ->
                com.phoneuse.digest.DigestModule.forPhone(c, modelIsLocal ?: com.phoneuse.digest.ModelLocality.SETTINGS)
            },
            // K57: who wrote, how many, the last fragments, from the message journal in one call (names only for the local model).
            d.context?.let { c -> com.phoneuse.digest.MessagesTodayModule.forPhone(c, modelIsLocal ?: com.phoneuse.digest.ModelLocality.SETTINGS) },
            // K38: new messages of WhatsApp, Telegram, mail and SMS from the notifications, and a confirmed reply through
            // a notification's own reply action; on a cloud model without names or texts.
            d.context?.let { c -> MessengerModule.forPhone(c, d.gate, modelIsLocal ?: com.phoneuse.digest.ModelLocality.SETTINGS) },
            // K29 (audit finding 10): on the local model, or after third-party text, every connector call asks.
            ConnectorModule(d.connectors, d.confirming, modelIsLocal) { d.historyTainted || d.runTainted() },
        )
    }
}
