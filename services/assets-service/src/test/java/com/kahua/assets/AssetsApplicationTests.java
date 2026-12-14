package com.kahua.assets;

import com.kahua.assets.entity.Operation;
import com.kahua.assets.entity.Shift;
import com.kahua.assets.repository.OperationRepository;
import com.kahua.assets.repository.ShiftRepository;
import com.kahua.assets.service.ShiftService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class AssetsApplicationTests {

	@Autowired
	private ShiftService shiftService;

	@Autowired
	private OperationRepository operationRepository;

	@Autowired
	private ShiftRepository shiftRepository;

	@Test
	void testActiveShiftsSearchReturnsCorrectOperationId() {
		List<Operation> operations = operationRepository.findAll();
		if (operations.isEmpty()) {
			Operation op = new Operation();
			op.setName("Seeded Test Operation");
			op.setOrgId(UUID.fromString("b0000000-0000-0000-0000-000000000002"));
			op.setIsActive(true);
			Operation savedOp = operationRepository.save(op);

			Shift shift = new Shift();
			shift.setName("Seeded Morning Shift");
			shift.setStatus("ACTIVE");
			shift.setOperation(savedOp);
			shiftRepository.save(shift);

			operations = operationRepository.findAll();
		}
		assertFalse(operations.isEmpty(), "Expected database to have seeded operations");

		for (Operation operation : operations) {
			UUID opId = operation.getOperationId();
			// Search for shifts associated with this operation under activeOperation = true
			List<Shift> shifts = shiftService.searchShifts(
					null, opId, null, null, null, null, null, null, null, null, null, null, true);

			for (Shift shift : shifts) {
				assertNotNull(shift.getOperation(), "Shift operation should not be null");
				assertEquals(opId, shift.getOperation().getOperationId(),
						"Expected shift operation ID to match the queried operation ID");
			}
		}
	}

}
