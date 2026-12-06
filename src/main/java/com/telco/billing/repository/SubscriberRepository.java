package com.telco.billing.repository;

import com.telco.billing.model.SubscriberAccount;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SubscriberRepository extends JpaRepository<SubscriberAccount, String> {
}
