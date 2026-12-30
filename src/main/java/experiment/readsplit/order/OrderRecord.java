package experiment.readsplit.order;

import jakarta.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "orders")
public class OrderRecord {
  @Id @GeneratedValue(strategy = GenerationType.IDENTITY) Long id;
  @Column(name = "ordered_at", nullable = false) LocalDateTime orderedAt;
  @Column(name = "amount", nullable = false) int amount;

  protected OrderRecord() {}

  public OrderRecord(LocalDateTime orderedAt, int amount) {
    this.orderedAt = orderedAt;
    this.amount = amount;
  }

  public Long id() { return id; }
}
