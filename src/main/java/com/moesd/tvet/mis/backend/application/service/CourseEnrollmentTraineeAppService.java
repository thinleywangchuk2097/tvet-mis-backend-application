package com.moesd.tvet.mis.backend.application.service;

import java.util.List;

import org.springframework.http.ResponseEntity;

import tools.jackson.databind.node.ObjectNode;
import com.moesd.tvet.mis.backend.application.dto.CourseEnrollmentTraineeAppdto;
import com.moesd.tvet.mis.backend.application.dto.SelectedTraineedto;

public interface CourseEnrollmentTraineeAppService {
	
	ResponseEntity<?> submitTrainee(CourseEnrollmentTraineeAppdto request);
	
	List<ObjectNode> getCourseAppliedTraineesByApplicationNo(String applicationNo);
	
	List<ObjectNode> getCourseAppliedTraineesReAssessmentByApplicationNo(String applicationNo);
	
	ResponseEntity<?> submitSelectedTrainee(SelectedTraineedto request);
	
	ResponseEntity<?> submitReassessmentTrainees(SelectedTraineedto request);
	
	ResponseEntity<?> updateTraineeApplication(SelectedTraineedto request);

	List<ObjectNode> getFailedTraineeDetails(String userId, String courseId, Integer certificationLevelId, Integer serviceId);
	
	ResponseEntity<?> selectUnselectTrainee(SelectedTraineedto request);
	
	List<ObjectNode> fetchAssignedAssessors(String applicationNo);
	
	ResponseEntity<?> removeTraineeFromSelectedProgramme(SelectedTraineedto request);

	/** Rejects one pending applicant (status 58) with remarks and informs them by SMS and email. */
	ResponseEntity<?> rejectTrainee(SelectedTraineedto request);
	
	
	
	

	java.util.Map<String, Object> checkAlreadyApplied(String courseApplicationNo, String cidNo, String referenceNo);
}
