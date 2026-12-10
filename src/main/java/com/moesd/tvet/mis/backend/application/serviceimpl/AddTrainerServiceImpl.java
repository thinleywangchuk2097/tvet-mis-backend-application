package com.moesd.tvet.mis.backend.application.serviceimpl;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import tools.jackson.databind.node.ObjectNode;
import com.moesd.tvet.mis.backend.application.dto.AddTrainerDto;
import com.moesd.tvet.mis.backend.application.exception.RecordNotFoundException;
import com.moesd.tvet.mis.backend.application.model.AddTrainer;
import com.moesd.tvet.mis.backend.application.model.RoleService;
import com.moesd.tvet.mis.backend.application.model.WorkFlowList;
import com.moesd.tvet.mis.backend.application.model.TrainerCourse;
import com.moesd.tvet.mis.backend.application.repository.AddTrainerRepository;
import com.moesd.tvet.mis.backend.application.repository.DropdownManagementRepository;
import com.moesd.tvet.mis.backend.application.repository.InstituteRegistrationDetailsRepository;
import com.moesd.tvet.mis.backend.application.repository.RoleServiceRepository;
import com.moesd.tvet.mis.backend.application.repository.TrainerCourseRepository;
import com.moesd.tvet.mis.backend.application.service.AddTrainerService;
import com.moesd.tvet.mis.backend.application.service.WorkTaskFlowService;
import com.moesd.tvet.mis.backend.application.utility.GenerateApplicationNumber;
import com.moesd.tvet.mis.backend.application.utility.ObjectToJson;

import jakarta.persistence.Tuple;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Service
@RequiredArgsConstructor
public class AddTrainerServiceImpl implements AddTrainerService {

    // response body keys and status values
    private static final String MESSAGE = "message";
    private static final String STATUS = "status";
    private static final String DATA = "data";
    private static final String SUCCESS = "SUCCESS";
    private static final String ERROR = "ERROR";

    private final AddTrainerRepository addTrainerRepository;
    private final TrainerCourseRepository trainerCourseRepository;
    private final ObjectToJson objectTojson;
    private final InstituteRegistrationDetailsRepository instituteRegistrationDetailsRepository;
    private final GenerateApplicationNumber generateApplicationNumber;
    private final WorkTaskFlowService workTaskFlowService;
    private final DropdownManagementRepository dropdownManagementRepository;
    private final RoleServiceRepository roleServiceRepository;

    // ---- Add Trainer workflow (same steps as the accreditor registration) ----
    private static final int SERVICE_ID = 2;
    private static final int STATUS_SUBMITTED = 55;
    private static final int STATUS_VERIFIED = 56;
    private static final int STATUS_APPROVED = 57;
    private static final int STATUS_REJECTED = 58;
    private static final int FIRST_REVIEWER_ROLE = 7; // QAS L1 verifies, TVETQC (22) approves
    private static final int TASK_UNCLAIMED = 18;
    private static final int TASK_COMPLETED = 20;
    private static final int DEFAULT_LOCATION_ID = 14;

    private static final int STATUS_ACTIVE_RECORD = 1; // 0 = deleted

    @Override
    @Transactional
    public ResponseEntity<?> submitTrainer(AddTrainerDto request) {
        try {
            log.info("Submitting new trainer: {}", request.getName());

            // Already in this institute, or still active at another institute -> not allowed
            String conflict = checkTrainerConflict(request.getCitizenId(), request.getWorkPermitNo(),
                request.getInstituteId(), null);
            if (conflict != null) {
                log.warn("Trainer not added: {}", conflict);
                return ResponseEntity.status(HttpStatus.CONFLICT).body(body(conflict, ERROR, null));
            }

            // Previously deleted (soft-deleted) record -> reactivate it with the new details
            Optional<AddTrainer> deleted = findMatchingTrainers(request).stream()
                .filter(t -> !isLive(t.getStatusId()))
                .findFirst();
            if (deleted.isPresent()) {
                return reactivateTrainer(request, deleted.get());
            }

            // Create new trainer entity
            AddTrainer trainer = AddTrainer.builder()
                .citizenId(request.getCitizenId())
                .workPermitNo(request.getWorkPermitNo())
                .name(request.getName())
                .specialization(request.getSpecialization())
                .genderId(request.getGenderId())
                .qualificationId(request.getQualificationId())
                .workExperience(request.getWorkExperience())
                .employmentTypeId(request.getEmploymentTypeId())
                .email(request.getEmail())
                .mobileNo(request.getMobileNo())
                .instituteId(request.getInstituteId())
                .joiningDate(request.getJoiningDate())
                .statusId(STATUS_SUBMITTED) // becomes 1 (active) when approved
                .active(activeFlag(request.getActive(), "Y"))
                .description(request.getDescription())
                .createdBy(request.getCreatedBy())
                .createdAt(new Date())
                .build();

            // Save trainer to database
            AddTrainer savedTrainer = addTrainerRepository.save(trainer);
            log.info("Trainer saved with ID: {}", savedTrainer.getId());

            // Save courses if present
            if (request.getCourses() != null && !request.getCourses().isEmpty()) {
                List<TrainerCourse> trainerCourses = buildCourses(request, savedTrainer);
                trainerCourseRepository.saveAll(trainerCourses);
                log.info("Saved {} courses for trainer ID: {}", trainerCourses.size(), savedTrainer.getId());
            }

            // Workflow: application no, Submitted, task for the first reviewer
            startWorkflow(savedTrainer);

            log.info("Trainer {} submitted for approval: {}", savedTrainer.getId(), savedTrainer.getApplicationNo());
            return ResponseEntity
                .status(HttpStatus.CREATED)
                .body(body("Trainer submitted for approval (Application No: " + savedTrainer.getApplicationNo() + ")",
                    SUCCESS, Map.of("id", savedTrainer.getId(), "applicationNo", savedTrainer.getApplicationNo())));

        } catch (Exception e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly(); // no trainer without its workflow
            log.error("Error submitting trainer: {}", e.getMessage(), e);
            return ResponseEntity
                .status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(body("Failed to submit trainer: " + e.getMessage(), ERROR, null));
        }
    }

    /** Trainer records (any institute, active or soft-deleted) with the same CID or work permit no. */
    private List<AddTrainer> findMatchingTrainers(AddTrainerDto request) {
        return findMatchingTrainers(request.getCitizenId(), request.getWorkPermitNo());
    }

    private List<AddTrainer> findMatchingTrainers(String citizenId, String workPermitNo) {
        List<AddTrainer> matches = new ArrayList<>();
        if (hasText(citizenId)) {
            matches.addAll(addTrainerRepository.findAllByCitizenId(citizenId.trim()));
        }
        if (hasText(workPermitNo)) {
            addTrainerRepository.findAllByWorkPermitNo(workPermitNo.trim()).stream()
                .filter(t -> matches.stream().noneMatch(m -> m.getId().equals(t.getId())))
                .forEach(matches::add);
        }
        return matches;
    }

    /**
     * Not allowed when the same CID / work permit no is already registered (not deleted) in this institute,
     * or is active (is_active not 'N') at another institute. Inactive or deleted records elsewhere are fine.
     */
    @Override
    public Map<String, Object> findInstituteTrainer(String citizenId, Integer instituteId) {
        String cid = citizenId == null ? "" : citizenId.trim();
        List<AddTrainer> registered = addTrainerRepository.findAllByCitizenId(cid).stream()
            .filter(t -> Integer.valueOf(STATUS_ACTIVE_RECORD).equals(t.getStatusId()))
            .filter(t -> instituteId != null && instituteId.equals(t.getInstituteId()))
            .toList();
        Optional<AddTrainer> active = registered.stream().filter(t -> !"N".equals(t.getActive())).findFirst();

        Map<String, Object> result = new HashMap<>();
        result.put("found", active.isPresent());
        if (active.isPresent()) {
            AddTrainer t = active.get();
            Map<String, Object> data = new HashMap<>();
            data.put("name", t.getName());
            data.put("genderId", t.getGenderId());
            data.put("qualificationId", t.getQualificationId());
            data.put("workExperience", t.getWorkExperience());
            result.put(DATA, data);
        } else if (!registered.isEmpty()) {
            result.put(MESSAGE, "Trainer with CID " + cid + " is marked Inactive in your institute.");
        } else {
            result.put(MESSAGE, "CID " + cid + " is not registered as a trainer in your institute. Add the trainer first.");
        }
        return result;
    }

    @Override
    public String checkTrainerConflict(String citizenId, String workPermitNo, Integer instituteId, Long excludeId) {
        String idLabel = hasText(citizenId) ? "Citizen ID " + citizenId.trim() : "Work Permit No " + workPermitNo;
        String trainerWith = "Trainer with " + idLabel; // start of every message below
        List<AddTrainer> current = findMatchingTrainers(citizenId, workPermitNo).stream()
            .filter(t -> isLive(t.getStatusId()))
            .filter(t -> excludeId == null || !excludeId.equals(t.getId()))
            .toList();

        Optional<AddTrainer> sameInstitute = current.stream()
            .filter(t -> instituteId != null && instituteId.equals(t.getInstituteId()))
            .findFirst();
        if (sameInstitute.isPresent()) {
            return isInReview(sameInstitute.get().getStatusId())
                ? trainerWith + " has already been submitted and is awaiting approval."
                : trainerWith + " is already registered in your institute.";
        }
        return current.stream()
            .filter(t -> !"N".equalsIgnoreCase(t.getActive()))
            .findFirst()
            .map(t -> trainerWith + " is currently active at " + instituteName(t.getInstituteId())
                + ". The trainer must be made inactive there before being added to your institute.")
            .orElse(null);
    }

    private String instituteName(Integer instituteId) {
        if (instituteId == null) {
            return "another institute";
        }
        return instituteRegistrationDetailsRepository.findById(instituteId.longValue())
            .map(r -> r.getProposedInstituteName())
            .filter(AddTrainerServiceImpl::hasText)
            .orElse("another institute");
    }

    /** Restores a soft-deleted trainer with the newly submitted details. */
    private ResponseEntity<?> reactivateTrainer(AddTrainerDto request, AddTrainer deleted) {
        log.info("Reactivating soft-deleted trainer id {} for {}", deleted.getId(), request.getName());
        request.setId(deleted.getId());
        if (request.getUpdatedBy() == null) {
            request.setUpdatedBy(request.getCreatedBy());
        }
        ResponseEntity<?> reactivated = updateTrainer(request);
        if (!reactivated.getStatusCode().is2xxSuccessful()) {
            return reactivated;
        }
        return ResponseEntity.status(HttpStatus.CREATED)
            .body(body("Trainer submitted for approval (previous record restored)", SUCCESS, null));
    }

    private static List<TrainerCourse> buildCourses(AddTrainerDto request, AddTrainer trainer) {
        return request.getCourses().stream()
            .map(courseDto -> TrainerCourse.builder()
                .courseId(courseDto.getCourseId())
                .trainer(trainer)
                .build())
            .toList();
    }

    /** "Y" or "N" from the request; anything else keeps the current value (new trainers default to Y). */
    private static String activeFlag(String requested, String current) {
        if ("Y".equalsIgnoreCase(requested) || "N".equalsIgnoreCase(requested)) {
            return requested.toUpperCase();
        }
        return current != null ? current : "Y";
    }

    /** Approved (1, or no status on old rows) or still in review (55, 56): counts as an existing trainer. */
    private static boolean isLive(Integer statusId) {
        return statusId == null || statusId == STATUS_ACTIVE_RECORD || isInReview(statusId);
    }

    private static boolean isInReview(Integer statusId) {
        return statusId != null && (statusId == STATUS_SUBMITTED || statusId == STATUS_VERIFIED);
    }

    /** New Add Trainer application: application no, Submitted status, workflow and a task for QAS L1. */
    private void startWorkflow(AddTrainer trainer) {
        String applicationNo = generateApplicationNumber.generateApplicationNumber(SERVICE_ID);
        trainer.setApplicationNo(applicationNo);
        trainer.setStatusId(STATUS_SUBMITTED);
        addTrainerRepository.save(trainer);

        Integer unclaimed = dropdownManagementRepository.findChildById(TASK_UNCLAIMED)
            .orElseThrow(() -> new RecordNotFoundException("Unclaimed status not found"));
        WorkFlowList workflow = workTaskFlowService.createWorkflow(applicationNo, trainer.getName(), SERVICE_ID,
            STATUS_SUBMITTED, FIRST_REVIEWER_ROLE, null);
        workTaskFlowService.createTaskFlow(applicationNo, unclaimed, FIRST_REVIEWER_ROLE, null, workflow, null,
            DEFAULT_LOCATION_ID);
    }

    private static boolean hasText(String value) {
        return value != null && !value.isEmpty();
    }

    // HashMap (not Map.of) because data can be null
    private static Map<String, Object> body(String message, String status, Object data) {
        Map<String, Object> response = new HashMap<>();
        response.put(MESSAGE, message);
        response.put(STATUS, status);
        response.put(DATA, data);
        return response;
    }

    @Override
    public List<ObjectNode> getAllTrainer(Integer instituteId) {
        try {
            log.info("Fetching all trainers for institute ID: {}", instituteId);

            List<Tuple> resultList = addTrainerRepository.getAllActiveTrainers(instituteId);
            List<ObjectNode> trainerList = objectTojson._toJson(resultList);

            log.info("Found {} trainers for institute ID: {}", trainerList.size(), instituteId);
            return trainerList;

        } catch (Exception e) {
            log.error("Error fetching trainers: {}", e.getMessage(), e);
            return List.of();
        }
    }

    @Override
    @Transactional
    public ResponseEntity<?> updateTrainer(AddTrainerDto request) {
        try {
            log.info("Updating trainer with ID: {}", request.getId());

            // Check if trainer exists
            Optional<AddTrainer> existingTrainerOpt = addTrainerRepository.findById(request.getId());
            if (existingTrainerOpt.isEmpty()) {
                return ResponseEntity
                    .status(HttpStatus.NOT_FOUND)
                    .body(body("Trainer not found with ID: " + request.getId(), ERROR, null));
            }

            AddTrainer existingTrainer = existingTrainerOpt.get();
            // a rejected or deleted trainer that is saved again goes back through the approval
            boolean resubmit = !isLive(existingTrainer.getStatusId());

            String conflict = checkTrainerConflict(request.getCitizenId(), request.getWorkPermitNo(),
                request.getInstituteId(), request.getId());
            if (conflict != null) {
                return ResponseEntity.status(HttpStatus.CONFLICT).body(body(conflict, ERROR, null));
            }

            // Update trainer entity
            existingTrainer.setCitizenId(request.getCitizenId());
            existingTrainer.setWorkPermitNo(request.getWorkPermitNo());
            existingTrainer.setSpecialization(request.getSpecialization());
            existingTrainer.setName(request.getName());
            existingTrainer.setGenderId(request.getGenderId());
            existingTrainer.setQualificationId(request.getQualificationId());
            existingTrainer.setWorkExperience(request.getWorkExperience());
            existingTrainer.setEmploymentTypeId(request.getEmploymentTypeId());
            existingTrainer.setEmail(request.getEmail());
            existingTrainer.setMobileNo(request.getMobileNo());
            existingTrainer.setInstituteId(request.getInstituteId());
            existingTrainer.setJoiningDate(request.getJoiningDate());
            existingTrainer.setActive(activeFlag(request.getActive(), existingTrainer.getActive()));
            existingTrainer.setDescription(request.getDescription());
            existingTrainer.setUpdatedBy(request.getUpdatedBy());
            existingTrainer.setUpdatedAt(new Date());

            // Save updated trainer
            AddTrainer updatedTrainer = addTrainerRepository.save(existingTrainer);
            log.info("Trainer updated with ID: {}", updatedTrainer.getId());

            // Update courses - delete existing and add new ones
            if (request.getCourses() != null) {
                trainerCourseRepository.deleteByTrainerId(updatedTrainer.getId());

                if (!request.getCourses().isEmpty()) {
                    List<TrainerCourse> trainerCourses = buildCourses(request, updatedTrainer);
                    trainerCourseRepository.saveAll(trainerCourses);
                    log.info("Updated {} courses for trainer ID: {}", trainerCourses.size(), updatedTrainer.getId());
                }
            }

            if (resubmit) {
                startWorkflow(updatedTrainer);
                log.info("Trainer {} resubmitted for approval: {}", updatedTrainer.getId(), updatedTrainer.getApplicationNo());
                return ResponseEntity.status(HttpStatus.OK).body(body("Trainer resubmitted for approval (Application No: "
                    + updatedTrainer.getApplicationNo() + ")", SUCCESS, null));
            }

            log.info("Trainer updated successfully with ID: {}", updatedTrainer.getId());
            return ResponseEntity
                .status(HttpStatus.OK)
                .body(body("Trainer updated successfully", SUCCESS, updatedTrainer));

        } catch (Exception e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            log.error("Error updating trainer: {}", e.getMessage(), e);
            return ResponseEntity
                .status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(body("Failed to update trainer: " + e.getMessage(), ERROR, null));
        }
    }

    @Override
    public List<ObjectNode> getInstituteTrainers(Integer instituteId) {
        return objectTojson._toJson(addTrainerRepository.getInstituteTrainers(instituteId));
    }

    @Override
    public List<ObjectNode> getTrainerByApplicationNo(String applicationNo) {
        return objectTojson._toJson(addTrainerRepository.getTrainerByApplicationNo(applicationNo));
    }

    /**
     * Review step of the Add Trainer workflow: QAS L1 verifies (56) or rejects (58), TVETQC approves
     * (57: the trainer becomes active, status 1) or rejects (58, remarks required).
     */
    @Override
    @Transactional
    public ResponseEntity<?> verifyTrainer(AddTrainerDto request) {
        try {
            String applicationNo = request.getApplicationNo();
            Integer statusId = request.getStatusId();
            Integer roleId = request.getAssignedRoleId();
            validateReview(applicationNo, statusId, roleId, request.getRemarks());

            RoleService next = roleServiceRepository.getNextAssignedRole(roleId, SERVICE_ID, statusId)
                .orElseThrow(() -> new RecordNotFoundException("Next assigned role not found"));
            AddTrainer trainer = addTrainerRepository.findByApplicationNo(applicationNo)
                .orElseThrow(() -> new RecordNotFoundException("Trainer application not found: " + applicationNo));
            if (!isInReview(trainer.getStatusId())) {
                throw new RecordNotFoundException("This application has already been processed.");
            }

            trainer.setStatusId(statusId == STATUS_APPROVED ? STATUS_ACTIVE_RECORD : statusId);
            trainer.setUpdatedAt(new Date());
            addTrainerRepository.save(trainer);

            Integer taskStatusId = dropdownManagementRepository
                .findChildById(statusId == STATUS_APPROVED ? TASK_COMPLETED : TASK_UNCLAIMED)
                .orElseThrow(() -> new RecordNotFoundException("Task status not found"));
            workTaskFlowService.updateWorkflow(applicationNo, statusId, roleId, request.getUserId(),
                request.getRemarks(), SERVICE_ID, null);
            // next task goes to the next role's queue, not to a particular user
            workTaskFlowService.updateTaskFlow(applicationNo, taskStatusId, next.getNextRoleId(), null,
                request.getRemarks());

            return ResponseEntity.ok(body(reviewMessage(statusId), SUCCESS,
                Map.of("applicationNo", applicationNo, "statusId", statusId)));
        } catch (RecordNotFoundException e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(body(e.getMessage(), ERROR, null));
        } catch (Exception e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            log.error("Failed to process trainer application {}", request.getApplicationNo(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(body("Failed to process the trainer application", ERROR, null));
        }
    }

    private static void validateReview(String applicationNo, Integer statusId, Integer roleId, String remarks) {
        if (!hasText(applicationNo)) {
            throw new RecordNotFoundException("applicationNo is required");
        }
        if (roleId == null) {
            throw new RecordNotFoundException("assigned RoleId is required");
        }
        if (statusId == null
            || (statusId != STATUS_VERIFIED && statusId != STATUS_APPROVED && statusId != STATUS_REJECTED)) {
            throw new RecordNotFoundException("statusId must be 56 (verify), 57 (approve) or 58 (reject)");
        }
        if (statusId == STATUS_REJECTED && (remarks == null || remarks.isBlank())) {
            throw new RecordNotFoundException("Remarks are required to reject the application");
        }
    }

    private static String reviewMessage(int statusId) {
        if (statusId == STATUS_APPROVED) {
            return "Trainer approved and added to the institute";
        }
        return statusId == STATUS_VERIFIED ? "Trainer application verified" : "Trainer application rejected";
    }

    @Override
    @Transactional
    public ResponseEntity<?> softDeleteTrainer(Long trainerId) {
        try {
            log.info("Soft deleting trainer with ID: {}", trainerId);

            // Check if trainer exists
            Optional<AddTrainer> existingTrainerOpt = addTrainerRepository.findById(trainerId);
            if (existingTrainerOpt.isEmpty()) {
                return ResponseEntity
                    .status(HttpStatus.NOT_FOUND)
                    .body(body("Trainer not found with ID: " + trainerId, ERROR, null));
            }

            // Soft delete by setting statusId to 0 (Inactive)
            AddTrainer trainer = existingTrainerOpt.get();
            trainer.setStatusId(0); // 0 for inactive/deleted
            trainer.setUpdatedAt(new Date());

            // Save to database
            AddTrainer deletedTrainer = addTrainerRepository.save(trainer);

            log.info("Trainer soft deleted successfully with ID: {}", trainerId);
            return ResponseEntity
                .status(HttpStatus.OK)
                .body(body("Trainer deleted successfully", SUCCESS, deletedTrainer));

        } catch (Exception e) {
            log.error("Error deleting trainer: {}", e.getMessage(), e);
            return ResponseEntity
                .status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(body("Failed to delete trainer: " + e.getMessage(), ERROR, null));
        }
    }
}
