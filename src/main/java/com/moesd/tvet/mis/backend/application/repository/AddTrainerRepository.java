package com.moesd.tvet.mis.backend.application.repository;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.NativeQuery;
import com.moesd.tvet.mis.backend.application.model.AddTrainer;
import jakarta.persistence.Tuple;

public interface AddTrainerRepository extends JpaRepository<AddTrainer, Long> {
	
	@NativeQuery("SELECT "
			+ "  t.id, "
			+ "  t.citizen_id, "
			+ "  t.specialization, "
			+ "  t.work_permit_no, "
			+ "  t.name, "
			+ "  t.gender_id, "
			+ "  t.qualification_id, "
			+ "  t.work_experience, "
			+ "  t.employment_type_id, "
			+ "  t.email, "
			+ "  t.mobile_no, "
			+ "  t.institute_id, "
			+ "  t.joining_date, "
			+ "  t.status_id, "
			+ "  COALESCE(t.is_active, 'Y') AS is_active, "
			+ "  t.description, "
			+ "  t.created_by, "
			+ "  t.created_at, "
			+ "  t.updated_by, "
			+ "  t.updated_at, "
			+ "  (SELECT "
			+ "    IFNULL ( "
			+ "      JSON_ARRAYAGG( "
			+ "        JSON_OBJECT( "
			+ "          'id', "
			+ "          tc.id, "
			+ "          'courseId', "
			+ "          tc.course_id "
			+ "        ) "
			+ "      ), "
			+ "      JSON_ARRAY () "
			+ "    ) "
			+ "  FROM "
			+ "    tbl_trainer_course_dtls tc "
			+ "  WHERE tc.trainer_id = t.id) AS courses "
			+ "FROM "
			+ "  tbl_trainer_dtls t "
			+ "WHERE t.institute_id = ? "
			+ "  AND t.status_id = 1 "
			+ "ORDER BY t.id DESC")
	List<Tuple> getAllActiveTrainers(Integer instituteId);

	/**
	 * The institute's own trainer list (Add Trainer page): approved trainers and those still in
	 * the workflow or rejected, with the workflow status name; deleted (0) trainers left out.
	 */
	@NativeQuery("SELECT "
			+ "  t.id, t.application_no, t.citizen_id, t.specialization, t.work_permit_no, t.name, "
			+ "  t.gender_id, t.qualification_id, t.work_experience, t.employment_type_id, t.email, "
			+ "  t.mobile_no, t.institute_id, t.joining_date, t.status_id, st.name AS status_name, "
			+ "  COALESCE(t.is_active, 'Y') AS is_active, t.description, t.created_by, t.created_at, "
			+ "  t.updated_by, t.updated_at, "
			+ "  (SELECT IFNULL(JSON_ARRAYAGG(JSON_OBJECT('id', tc.id, 'courseId', tc.course_id)), JSON_ARRAY()) "
			+ "   FROM tbl_trainer_course_dtls tc WHERE tc.trainer_id = t.id) AS courses "
			+ "FROM tbl_trainer_dtls t "
			+ "  LEFT JOIN tbl_dropdown_child_master st ON st.id = t.status_id "
			+ "WHERE t.institute_id = ? "
			+ "  AND COALESCE(t.status_id, 1) IN (1, 55, 56, 58) "
			+ "ORDER BY t.id DESC")
	List<Tuple> getInstituteTrainers(Integer instituteId);

	/** One Add Trainer application with names for the reviewer's view page. */
	@NativeQuery("SELECT "
			+ "  t.id, t.application_no, t.citizen_id, t.work_permit_no, t.name, t.specialization, "
			+ "  t.gender_id, g.name AS gender_name, t.qualification_id, q.name AS qualification_name, "
			+ "  t.work_experience, t.employment_type_id, et.name AS employment_type_name, t.email, "
			+ "  t.mobile_no, t.institute_id, ir.proposed_institute_name AS institute_name, "
			+ "  ir.registration_no AS institute_registration_no, t.joining_date, t.status_id, "
			+ "  st.name AS status_name, COALESCE(t.is_active, 'Y') AS is_active, t.description, "
			+ "  t.created_at, "
			+ "  (SELECT w.wf_remarks FROM tbl_workflow_dtls w WHERE w.application_no = t.application_no "
			+ "   ORDER BY w.id DESC LIMIT 1) AS remarks "
			+ "FROM tbl_trainer_dtls t "
			+ "  LEFT JOIN tbl_dropdown_child_master g ON g.id = t.gender_id "
			+ "  LEFT JOIN tbl_dropdown_child_master q ON q.id = t.qualification_id "
			+ "  LEFT JOIN tbl_dropdown_child_master et ON et.id = t.employment_type_id "
			+ "  LEFT JOIN tbl_dropdown_child_master st ON st.id = t.status_id "
			+ "  LEFT JOIN tbl_institute_registration_dtls ir ON ir.institute_id = t.institute_id "
			+ "WHERE t.application_no = ?")
	List<Tuple> getTrainerByApplicationNo(String applicationNo);

	Optional<AddTrainer> findByApplicationNo(String applicationNo);

	Optional<AddTrainer> findByCitizenId(String citizenId);

	// every trainer record (any institute, any status) with this CID / work permit no
	List<AddTrainer> findAllByCitizenId(String citizenId);

	List<AddTrainer> findAllByWorkPermitNo(String workPermitNo);

	Optional<AddTrainer> findByWorkPermitNo(String workPermitNo);
}
