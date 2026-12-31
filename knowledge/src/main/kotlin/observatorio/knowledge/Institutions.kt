package observatorio.knowledge

import java.time.LocalDate

/** What sort of thing a figure about "a bank" is about. */
enum class InstitutionKind {
    /** A company, as the national register of legal entities knows it. */
    LEGAL_ENTITY,

    /** What a supervisor authorises and names in its registers. It is run by one legal entity. */
    OPERATING_INSTITUTION,

    /** Several institutions reported as one. Its figures include those of its members. */
    REPORTING_GROUP,
}

/** The code lists that identify institutions. A code is unique within its own list only. */
enum class InstitutionScheme(val code: String, val kind: InstitutionKind, val pattern: Regex) {
    /** The first eight digits of a CNPJ, which all establishments of a company share. */
    CNPJ_ROOT("cnpj-root", InstitutionKind.LEGAL_ENTITY, Regex("\\d{8}")),
    BCB_INSTITUTION("bcb-institution", InstitutionKind.OPERATING_INSTITUTION, Regex("\\d{8}")),
    BCB_PRUDENTIAL_CONGLOMERATE("bcb-prudential-conglomerate", InstitutionKind.REPORTING_GROUP, Regex("C\\d{7}")),
    BCB_FINANCIAL_CONGLOMERATE("bcb-financial-conglomerate", InstitutionKind.REPORTING_GROUP, Regex("C\\d{7}")),
    ;

    fun id(code: String) = "${this.code}-$code"
}

/**
 * An identity, and nothing that can change. Names, segments and groups are [InstitutionStatement]s.
 *
 * [legalEntityId] is set exactly for an operating institution.
 */
data class Institution(val scheme: InstitutionScheme, val code: String, val legalEntityId: String? = null) {
    val id: String = scheme.id(code)
    val kind: InstitutionKind get() = scheme.kind

    init {
        require(scheme.pattern.matches(code)) { "'$code' is not a valid ${scheme.code} code" }
        require((legalEntityId != null) == (kind == InstitutionKind.OPERATING_INSTITUTION)) { "$id: only an operating institution has a legal entity" }
    }
}

/**
 * What one register says about one institution for one period.
 *
 * [register] is also the consolidation scope: the same institution can stand in several registers, for itself in one and
 * as part of [groupIds] in another. [name] is null exactly when the institution is no longer [listed] for a period in
 * which an earlier edition had it.
 */
data class InstitutionStatement(
    val institutionId: String,
    val register: String,
    val period: ReferencePeriod,
    val name: String?,
    val source: ArtifactPointer,
    /** Of whom the figures of these groups include its own, in this period. */
    val groupIds: List<String> = emptyList(),
    /** What else the register says, by our name for it, such as `segment`. */
    val attributes: Map<String, String> = emptyMap(),
) {
    val listed: Boolean get() = name != null

    init {
        require(period.startAt == null) { "A register covers whole days" }
        require(institutionId !in groupIds) { "$institutionId cannot be a member of itself" }
        require(name == null || name.isNotBlank()) { "$institutionId: a name cannot be blank" }
        require(listed || groupIds.isEmpty() && attributes.isEmpty()) { "$institutionId: nothing can be said about an institution that is not listed" }
    }

    /** True if both say the same, wherever they were read. */
    fun sameContentAs(other: InstitutionStatement) =
        institutionId == other.institutionId && register == other.register && period == other.period && name == other.name &&
            groupIds.toSet() == other.groupIds.toSet() && attributes == other.attributes

    companion object {
        /** The size and risk class that sets how strictly an institution is supervised: S1 to S5. */
        const val SEGMENT = "segment"
    }
}

/** An institution with the name the latest period gives it. [name] is null if no register was read, as for legal entities. */
data class NamedInstitution(val institution: Institution, val name: String?)

data class InstitutionFilter(val kind: InstitutionKind? = null, val memberOf: String? = null, val periodStart: LocalDate? = null) {
    init {
        require((memberOf == null) == (periodStart == null)) { "Membership can only be asked for a period, since it changes" }
        requireReadable(memberOf)
        requireReadableTimes(listOf(periodStart))
    }
}

interface InstitutionReader {
    suspend fun institutionsById(ids: Set<String>): Map<String, NamedInstitution>

    /** Those with every one of the [searchWords] of [search] in any name they ever had, or in their code. By ID. */
    suspend fun institutions(search: String? = null, filter: InstitutionFilter = InstitutionFilter(), limit: Int, offset: Int = 0): Page<NamedInstitution>

    /** What [register] says for the period starting on [periodStart], as last corrected. By institution. Omits the unlisted. */
    suspend fun register(register: String, periodStart: LocalDate): List<Noted<InstitutionStatement>>

    /** Every statement about [institutionId], corrected ones included. Latest period first, then latest commit. */
    suspend fun statementsAbout(institutionId: String, limit: Int): List<Noted<InstitutionStatement>>

    /** First days of the periods that [register] was read for, ascending. */
    suspend fun registerPeriods(register: String): List<LocalDate>
}

/**
 * Pairs among [institutions] where one's figures already include the other's, directly or through other groups.
 *
 * Adding both would count the member twice. [statements] are those of one period, from any registers.
 */
fun overlapsAmong(institutions: Set<String>, statements: Collection<InstitutionStatement>): List<Pair<String, String>> {
    val groups = statements.groupBy({ it.institutionId }, { it.groupIds }).mapValues { (_, all) -> all.flatten().toSet() }
    return institutions.sorted().flatMap { member ->
        val above = linkedSetOf<String>()
        val open = ArrayDeque(groups[member].orEmpty())
        while (open.isNotEmpty()) open.removeFirst().let { if (above.add(it)) open += groups[it].orEmpty() }
        above.filter { it in institutions && it != member }.map { member to it }
    }
}
