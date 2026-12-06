package com.telco.billing.repository;

import com.telco.billing.model.OutboxEvent;
import com.telco.billing.model.OutboxEvent.Status;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, String> {
    List<OutboxEvent> findByStatusOrderByCreatedAtAsc(Status status, Pageable pageable);
    long countByStatus(Status status);
}
