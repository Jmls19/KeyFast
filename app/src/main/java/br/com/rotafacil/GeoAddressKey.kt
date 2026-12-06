package br.com.rotafacil

import java.text.Normalizer
import java.util.Locale

/**
 * Builds a stable geographic key for a delivery address.
 * CEP is part of the identity whenever available, preventing same-street,
 * same-number addresses in different postal areas from sharing coordinates.
 */
internal fun buildDeliveryAddressKey(address: String, number: String, cep: String): String {
    fun normalize(value: String): String =
        Normalizer.normalize(value.trim().lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()

    val street = normalize(address)
        .replace(Regex("^(rua|r|av|avenida|travessa|tv|estrada|est)\\s+"), "")
    val normalizedNumber = normalize(number).replace(" ", "")
    val cepDigits = cep.filter { it.isDigit() }

    return if (street.isNotBlank() && normalizedNumber.isNotBlank()) {
        street + "|" + normalizedNumber +
            if (cepDigits.isNotBlank()) "|cep:" + cepDigits else ""
    } else {
        street + "|" + normalizedNumber + "|" + cepDigits
    }
}
