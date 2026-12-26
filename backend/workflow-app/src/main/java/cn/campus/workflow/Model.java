package cn.campus.workflow;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.OffsetDateTime;
import java.util.List;

final class Model {
  private Model() {}

  record User(long id, String username, String displayName, String department, List<String> roles) {
    boolean has(String role) {
      return roles != null && roles.contains(role);
    }
  }

  record Classroom(
      long id,
      String name,
      String building,
      int floor,
      String department,
      String openTime,
      String closeTime,
      boolean enabled,
      int seatCount) {}

  record ApplicationInput(
      Long classroomId, OffsetDateTime startTime, OffsetDateTime endTime, String purpose) {}

  record RepairSeat(long id, String label) {}

  // Omit absent seatId from the serialized idempotency signature of legacy room reports.
  record RepairInput(
      Long classroomId,
      String description,
      @JsonInclude(JsonInclude.Include.NON_NULL) Long seatId) {}

  record CommentInput(String comment) {}

  record ReviewInput(String comment, Long revision) {}

  record ResubmitInput(String purpose, Long revision) {}

  record ApprovalPolicyView(
      int steps, String timeout, List<Integer> reviewSteps, boolean legacyReview) {}

  record ApprovalHistory(
      long id,
      int step,
      long revision,
      String action,
      Long actorId,
      String actorName,
      String comment,
      String requestId,
      OffsetDateTime createdAt) {}

  record AssignmentInput(Long technicianId, String reason, Long expectedTechnicianId) {}

  record RepairHistory(
      long id,
      String action,
      long actorId,
      String actorName,
      Long previousTechnicianId,
      Long technicianId,
      String reason,
      String requestId,
      OffsetDateTime createdAt) {}

  record CompletionInput(String note) {}

  record ApplicationView(
      long id,
      long classroomId,
      String classroomName,
      long applicantId,
      String applicantName,
      OffsetDateTime startTime,
      OffsetDateTime endTime,
      String purpose,
      String status,
      String comment,
      String pendingAction,
      String lastError,
      int currentStep,
      int totalSteps,
      long revision,
      OffsetDateTime approvalDeadline,
      String applicantDepartment) {}

  record RepairView(
      long id,
      long classroomId,
      String classroomName,
      Long seatId,
      String seatLabel,
      long reporterId,
      String reporterName,
      Long technicianId,
      String technicianName,
      String description,
      String status,
      String note,
      String comment,
      String pendingAction,
      String lastError,
      OffsetDateTime createdAt,
      OffsetDateTime repairDeadline) {}

  record RepairReviewInput(java.math.BigDecimal rating, String comment) {}

  record RepairReview(
      long repairId, long reviewerId, int rating, String comment, OffsetDateTime reviewedAt) {}

  record RepairEscalation(
      long id,
      long repairId,
      int level,
      String observedStatus,
      OffsetDateTime deadline,
      OffsetDateTime escalatedAt,
      String requestId,
      String notificationStatus) {}

  record Restriction(
      long version,
      boolean active,
      long classroomId,
      OffsetDateTime startTime,
      OffsetDateTime endTime,
      long actorId,
      String requestId,
      Boolean systemRelease,
      Long seatId) {}

  record RestrictionAck(long version, boolean active, boolean applied) {}

  record AuditLog(
      long id,
      long actorId,
      String sourceType,
      long sourceId,
      String action,
      String requestId,
      OffsetDateTime createdAt) {}

  record Error(String code, String message, String requestId) {}

  record Result(int status, String json) {}

  record Mutation(String type, long id, Long outboxId) {}

  record Intent(
      long id,
      String type,
      long sourceId,
      long version,
      boolean active,
      long classroomId,
      Long seatId,
      OffsetDateTime start,
      OffsetDateTime end,
      long actorId,
      String requestId,
      String action,
      String previousStatus,
      String targetStatus,
      String attemptToken,
      int attempts) {}
}
