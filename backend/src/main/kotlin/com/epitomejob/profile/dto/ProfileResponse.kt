package com.epitomejob.profile.dto

import com.epitomejob.profile.model.Profile
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** What the profile endpoints return. Controllers never expose the entity. */
data class ProfileResponse(
  val id: UUID,
  val userId: UUID,
  /**
   * The account holder's full name, from identity.users (the login account),
   * not from the job-seeker profile itself. The profile has no name field;
   * the greeting and anywhere else that addresses the user read this.
   */
  val fullName: String,
  val headline: String?,
  val summary: String?,
  val location: String?,
  val workType: String?,
  val salaryMin: Int?,
  val salaryMax: Int?,
  val currency: String,
  val visibility: String,
  val skills: List<String>,
  val h1bClockStartDate: LocalDate?,
  val completeness: Int,
  val createdAt: Instant,
  val updatedAt: Instant,
  val linkedinUrl: String?,
  val workAuthorization: String?,
) {
  companion object {
    @JvmStatic
    fun from(
      p: Profile,
      fullName: String,
    ): ProfileResponse {
      val skills = p.skills.sorted()
      return ProfileResponse(
        p.id,
        p.userId,
        fullName,
        p.headline,
        p.summary,
        p.location,
        p.workType,
        p.salaryMin,
        p.salaryMax,
        p.currency,
        p.visibility,
        skills,
        p.h1bClockStartDate,
        p.completeness,
        p.createdAt,
        p.updatedAt,
        p.linkedinUrl,
        p.workAuthorization,
      )
    }
  }
}
