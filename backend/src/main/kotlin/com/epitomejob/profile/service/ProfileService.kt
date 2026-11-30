package com.epitomejob.profile.service

import com.epitomejob.common.constants.AppConstants
import com.epitomejob.common.util.SecurityUtil
import com.epitomejob.identity.repository.UserRepository
import com.epitomejob.matching.service.MatchScoreCache
import com.epitomejob.profile.dto.ProfileResponse
import com.epitomejob.profile.dto.ProfileUpdateRequest
import com.epitomejob.profile.model.Profile
import com.epitomejob.profile.repository.ProfileRepository
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException

@Service
class ProfileService(
  private val profiles: ProfileRepository,
  private val users: UserRepository,
  // Nullable so the cache can stay off (tests, or a deployment without
  // Redis). A profile edit changes the match inputs, so it must evict
  // the user's cached match scores (System Design p.2).
  private val matchCache: MatchScoreCache? = null,
) {
  /**
   * The account holder's full name, from identity.users. The job-seeker
   * profile has no name field; the greeting (and anything that addresses
   * the user) reads it from the profile response instead. Falls back to
   * "" when the account row is missing (cannot happen for an authenticated
   * user, but never fail the profile read over it).
   */
  private fun fullNameFor(userId: java.util.UUID): String = users.findById(userId).map { it.fullName }.orElse("")

  @Transactional
  fun upsertMe(incoming: ProfileUpdateRequest): ProfileResponse {
    val userId = SecurityUtil.currentUserId()
    // Fail fast, before loading the profile: a bad LinkedIn URL, work
    // authorisation or visibility is a 400 with no side effects.
    validateIncoming(incoming)
    val profile = profiles.findByUserId(userId).orElseGet { Profile(userId) }
    applyUpdates(profile, incoming)
    profile.completeness = profile.computeCompleteness()
    profile.touch()
    val saved = profiles.save(profile)
    // The profile feeds the match scores: drop the user's cached lists
    // so the next /matching call recomputes from the new inputs.
    matchCache?.evictForUser(userId)
    return ProfileResponse.from(saved, fullNameFor(userId))
  }

  /** The three fail-fast 400s, before any profile load or side effect. */
  private fun validateIncoming(incoming: ProfileUpdateRequest) {
    validateLinkedIn(incoming.linkedinUrl)
    validateWorkAuthorization(incoming.workAuthorization)
    validateVisibility(incoming.visibility)
  }

  private fun validateLinkedIn(linkedinUrl: String?) {
    if (linkedinUrl != null &&
      !linkedinUrl.startsWith("http://") &&
      !linkedinUrl.startsWith("https://")
    ) {
      throw ResponseStatusException(HttpStatus.BAD_REQUEST, AppConstants.Errors.INVALID_LINKEDIN_URL)
    }
  }

  private fun validateWorkAuthorization(workAuthorization: String?) {
    if (workAuthorization != null &&
      !AppConstants.Profile.WORK_AUTHORIZATIONS.contains(workAuthorization)
    ) {
      throw ResponseStatusException(
        HttpStatus.BAD_REQUEST,
        AppConstants.Errors.INVALID_WORK_AUTHORIZATION,
      )
    }
  }

  private fun validateVisibility(visibility: String?) {
    if (visibility != null &&
      AppConstants.Profile.VISIBILITY_PUBLIC != visibility &&
      AppConstants.Profile.VISIBILITY_PRIVATE != visibility
    ) {
      throw ResponseStatusException(HttpStatus.BAD_REQUEST, AppConstants.Errors.INVALID_VISIBILITY)
    }
  }

  /** Applies every non-null incoming field to the profile (null = unchanged). */
  private fun applyUpdates(
    profile: Profile,
    incoming: ProfileUpdateRequest,
  ) {
    if (incoming.headline != null) profile.headline = incoming.headline
    if (incoming.summary != null) profile.summary = incoming.summary
    if (incoming.location != null) profile.location = incoming.location
    if (incoming.workType != null) profile.workType = incoming.workType
    if (incoming.salaryMin != null) profile.salaryMin = incoming.salaryMin
    if (incoming.salaryMax != null) profile.salaryMax = incoming.salaryMax
    if (incoming.skills != null) {
      profile.skills =
        incoming.skills
          .filterNotNull()
          .map { it.trim() }
          .filter { it.isNotEmpty() }
          .distinct()
          .toMutableSet()
    }
    if (incoming.h1bClockStartDate != null) profile.h1bClockStartDate = incoming.h1bClockStartDate
    if (incoming.currency != null) profile.currency = incoming.currency
    if (incoming.visibility != null) profile.visibility = incoming.visibility
    if (incoming.linkedinUrl != null) profile.linkedinUrl = incoming.linkedinUrl
    if (incoming.workAuthorization != null) profile.workAuthorization = incoming.workAuthorization
  }

  @Transactional(readOnly = true)
  fun getMe(): ProfileResponse {
    val userId = SecurityUtil.currentUserId()
    return ProfileResponse.from(
      profiles.findByUserId(userId).orElseGet { Profile(userId) },
      fullNameFor(userId),
    )
  }
}
