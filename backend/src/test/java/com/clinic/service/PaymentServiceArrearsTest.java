package com.clinic.service;

import com.clinic.entity.Payment;
import com.clinic.entity.User;
import com.clinic.repository.PaymentRepository;
import com.clinic.repository.PrescriptionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 验收 BUG「医生在费用管理页给病人登记欠费后，系统返回成功，
 * 但该笔费用仍停留在待支付队列，欠费视图里找不到它」。
 * 不变量：
 * - 登记欠费后，该费用 status = 4(欠费)，是独立状态；
 * - 医生侧「待支付视图」(status IN 0,2) 不再包含它；
 * - 医生侧「欠费视图」(status = 4) 必须包含它。
 */
class PaymentServiceArrearsTest {

    private static final Long DOCTOR_ID = 100L;

    private PaymentRepository paymentRepository;
    private PrescriptionRepository prescriptionRepository;
    private PaymentService paymentService;

    @BeforeEach
    void setUp() {
        paymentRepository = mock(PaymentRepository.class);
        prescriptionRepository = mock(PrescriptionRepository.class);
        paymentService = new PaymentService(paymentRepository, prescriptionRepository);
    }

    private Payment newPendingPayment(Long id) {
        Payment payment = new Payment();
        payment.setId(id);
        payment.setPaymentNo("PAY-" + id);
        payment.setStatus(0);
        payment.setTotalAmount(new BigDecimal("200.00"));
        payment.setPaidAmount(BigDecimal.ZERO);
        return payment;
    }

    private User newUser(Long id) {
        User user = new User();
        user.setId(id);
        user.setRealName("用户-" + id);
        return user;
    }

    @Test
    @DisplayName("登记欠费后，缴费单状态应被置为 4(欠费)，并保存到仓库")
    void registerArrears_shouldSetStatusToArrears() {
        Payment payment = newPendingPayment(1L);
        User operator = newUser(99L);
        when(paymentRepository.findById(1L)).thenReturn(Optional.of(payment));
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));

        paymentService.registerArrears(1L, "病人申请分期", operator);

        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepository, times(1)).save(captor.capture());
        Payment saved = captor.getValue();

        assertThat(saved.getStatus())
                .as("登记欠费后状态必须切换到 4(欠费)，不能继续停留在待支付")
                .isEqualTo(4);
        assertThat(saved.getOperator()).isSameAs(operator);
        assertThat(saved.getRemark()).contains("欠费登记：病人申请分期");
    }

    @Test
    @DisplayName("登记欠费后，医生「待支付视图」不应再包含该费用")
    void afterRegisterArrears_notInDoctorPendingView() {
        Payment toBeArrears = newPendingPayment(2L);
        Payment stillPending = newPendingPayment(20L);

        when(paymentRepository.findById(2L)).thenReturn(Optional.of(toBeArrears));
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));

        // 仓库以真实语义模拟：按医生 + status IN (0,2) 查询，filter 实时随 entity 状态生效
        when(paymentRepository.findByDoctorIdAndStatusInOrderByCreateTimeDesc(eq(DOCTOR_ID), anyList()))
                .thenAnswer(inv -> {
                    List<Integer> statuses = inv.getArgument(1);
                    return Stream.of(toBeArrears, stillPending)
                            .filter(p -> statuses.contains(p.getStatus()))
                            .toList();
                });

        // 登记欠费前
        List<Payment> before = paymentService.findPendingByDoctor(DOCTOR_ID);
        assertThat(before).extracting(Payment::getId).containsExactlyInAnyOrder(2L, 20L);

        // 执行登记欠费
        paymentService.registerArrears(2L, "下次复诊补缴", newUser(99L));

        // 登记欠费后
        List<Payment> after = paymentService.findPendingByDoctor(DOCTOR_ID);
        assertThat(after)
                .as("已登记欠费的缴费单不应再停留在医生侧待支付视图")
                .extracting(Payment::getId)
                .doesNotContain(2L)
                .containsExactly(20L);
    }

    @Test
    @DisplayName("登记欠费后，医生「欠费视图」应能找到该笔费用，且仅查 status=4")
    void afterRegisterArrears_visibleInDoctorArrearsView() {
        Payment payment = newPendingPayment(3L);
        when(paymentRepository.findById(3L)).thenReturn(Optional.of(payment));
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));

        paymentService.registerArrears(3L, "无力支付", newUser(99L));

        when(paymentRepository.findByDoctorIdAndStatusOrderByCreateTimeDesc(DOCTOR_ID, 4))
                .thenReturn(List.of(payment));

        List<Payment> arrears = paymentService.findArrearsByDoctor(DOCTOR_ID);

        verify(paymentRepository).findByDoctorIdAndStatusOrderByCreateTimeDesc(eq(DOCTOR_ID), eq(4));
        assertThat(arrears)
                .as("欠费视图中必须能找到刚刚登记的欠费单")
                .extracting(Payment::getId)
                .containsExactly(3L);
        assertThat(arrears.get(0).getStatus()).isEqualTo(4);
    }

    @Test
    @DisplayName("待支付视图与欠费视图状态域应严格不相交（0,2 vs 4）")
    void pendingAndArrearsViewsAreDisjoint() {
        Payment a = newPendingPayment(11L); a.setStatus(0);
        Payment b = newPendingPayment(12L); b.setStatus(2);
        Payment c = newPendingPayment(13L); c.setStatus(4);
        Payment d = newPendingPayment(14L); d.setStatus(1);

        when(paymentRepository.findByDoctorIdAndStatusInOrderByCreateTimeDesc(eq(DOCTOR_ID), anyList()))
                .thenAnswer(inv -> {
                    List<Integer> statuses = inv.getArgument(1);
                    return Stream.of(a, b, c, d)
                            .filter(p -> statuses.contains(p.getStatus()))
                            .toList();
                });
        when(paymentRepository.findByDoctorIdAndStatusOrderByCreateTimeDesc(eq(DOCTOR_ID), eq(4)))
                .thenReturn(List.of(c));

        List<Payment> pending = paymentService.findPendingByDoctor(DOCTOR_ID);
        List<Payment> arrears = paymentService.findArrearsByDoctor(DOCTOR_ID);

        assertThat(pending).extracting(Payment::getId).containsExactlyInAnyOrder(11L, 12L);
        assertThat(arrears).extracting(Payment::getId).containsExactly(13L);
        assertThat(pending).doesNotContainAnyElementsOf(arrears);
    }

    @Test
    @DisplayName("已支付的缴费单不能再被登记欠费")
    void cannotRegisterArrearsOnPaidPayment() {
        Payment payment = newPendingPayment(4L);
        payment.setStatus(1);
        when(paymentRepository.findById(4L)).thenReturn(Optional.of(payment));

        assertThatThrownBy(() ->
                paymentService.registerArrears(4L, "测试", newUser(99L)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("已支付");

        verify(paymentRepository, never()).save(any(Payment.class));
    }

    @Test
    @DisplayName("已登记欠费的缴费单不应被重复登记")
    void cannotRegisterArrearsTwice() {
        Payment payment = newPendingPayment(5L);
        payment.setStatus(4);
        when(paymentRepository.findById(5L)).thenReturn(Optional.of(payment));

        assertThatThrownBy(() ->
                paymentService.registerArrears(5L, "再次登记", newUser(99L)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("欠费");

        verify(paymentRepository, never()).save(any(Payment.class));
    }
}
