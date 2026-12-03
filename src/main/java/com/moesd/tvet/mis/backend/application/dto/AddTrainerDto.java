package com.moesd.tvet.mis.backend.application.dto;

import java.time.LocalDate;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AddTrainerDto {

	private Long id;

	private String citizenId;

	private String workPermitNo;

	private String name;
	
    private String specialization;
    
	private Integer genderId;

	private Integer qualificationId;

	private String workExperience;

	private Integer employmentTypeId;

	private String email;

	private String mobileNo;

	private Integer instituteId;

	private LocalDate joiningDate;

	private Integer statusId;

	/** Y = active, N = inactive */
	private String active;

	private String description;

	private Integer createdBy;

	private Integer updatedBy;

	// ---- Add Trainer workflow (service 2) ----
	private String applicationNo;

	private Integer serviceId;

	/** role acting on the application (submit: first reviewer; verify: the reviewer's own role) */
	private Integer assignedRoleId;

	/** acting user (reviewer) */
	private String userId;

	private String remarks;
	// Documents
	//private Documentdto[] documents;

	private List<TrainerCourseDto> courses;
}
