package my.spectrum.notify

/**
 * How a UM place is named in every place field ([placeField]): its name and the short names people search by that
 * are not in the name already ("Raja Dr Nazrin Shah RC · KK12").
 */
fun ShuttleModel.Place.label(): String =
    name + aka.filter { a -> !name.contains(a, true) && a.none { it == ' ' } }
        .takeIf { it.isNotEmpty() }?.joinToString(", ", " · ").orEmpty()
