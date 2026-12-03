package com.moesd.tvet.mis.backend.application.model;

import java.time.LocalDate;
import java.util.Date;
import java.util.List;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Entity
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Table(name = "tbl_trainer_dtls")
public class AddTrainer {
	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	private String citizenId;

	private String workPermitNo;

	private String name;

	private Integer genderId;
	
	private Integer qualificationId;
	
	private String workExperience;
	
	private String specialization;
    
	private Integer employmentTypeId;
	
	private String email;
	
	private String mobileNo;
	
	private Integer instituteId;
	
	private LocalDate joiningDate;
	
	/**
	 * 1 = approved / active, 0 = deleted; while in the Add Trainer workflow (service 2):
	 * 55 submitted, 56 verified, 58 rejected
	 */
	private Integer statusId;

	/** Add Trainer workflow application no (null for trainers added before the workflow) */
	@Column(name = "application_no", length = 50)
	private String applicationNo;

	/** Y = active, N = inactive (set from the edit form; separate from statusId 0 = deleted) */
	@Column(name = "is_active", length = 1)
	private String active;
	
	private String description;

	private Integer createdBy;

	private Date createdAt;

	private Integer updatedBy;

	private Date updatedAt;

	@OneToMany(mappedBy = "trainer", cascade = CascadeType.ALL, orphanRemoval = true)
	private List<TrainerCourse> trainerCourse;
}
