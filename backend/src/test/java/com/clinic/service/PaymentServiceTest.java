package com.clinic.service;

import com.clinic.entity.Payment;
import com.clinic.entity.User;
import com.clinic.repository.PaymentRepository;
import com.clinic.repository.PrescriptionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PaymentServiceTest {

    @Mock
    private PaymentRepository paymentRepository;

    @Mock
    private PrescriptionRepository prescriptionRepository;

    @InjectMocks
    private PaymentService paymentService;

    private User testPatient;
    private User testOperator;
    private Payment unpaidPayment;
    private Payment partialPayment;

    @BeforeEach
    void setUp() {
        testPatient = new User();
        testPatient.setId(1L);
        testPatient.setRealName("测试病人");

        testOperator = new User();
        testOperator.setId(2L);
        testOperator.setRealName("张医生");

        unpaidPayment = new Payment();
        unpaidPayment.setId(1L);
        unpaidPayment.setPaymentNo("PAY20260101001");
        unpaidPayment.setPatient(testPatient);
        unpaidPayment.setTotalAmount(new BigDecimal("100.00"));
        unpaidPayment.setPaidAmount(BigDecimal.ZERO);
        unpaidPayment.setStatus(0);

        partialPayment = new Payment();
        partialPayment.setId(2L);
        partialPayment.setPaymentNo("PAY20260101002");
        partialPayment.setPatient(testPatient);
        partialPayment.setTotalAmount(new BigDecimal("100.00"));
        partialPayment.setPaidAmount(new BigDecimal("30.00"));
        partialPayment.setStatus(2);
    }

    @Test
    @DisplayName("登记欠费后，费用状态变为欠费（4）")
    void registerArrears_shouldChangeStatusToArrears() {
        when(paymentRepository.findById(1L)).thenReturn(Optional.of(unpaidPayment));
        when(paymentRepository.save(any(Payment.class))).thenAnswer(invocation -> invocation.getArgument(0));

        paymentService.registerArrears(1L, "病人暂时没钱，下次复诊补缴", testOperator);

        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepository).save(captor.capture());
        Payment saved = captor.getValue();

        assertEquals(4, saved.getStatus());
        assertEquals("欠费", saved.getStatusText());
    }

    @Test
    @DisplayName("登记欠费后，费用从待支付队列移除（待支付不包含状态4）")
    void registerArrears_shouldRemoveFromPendingQueue() {
        Payment arrearsPayment = new Payment();
        arrearsPayment.setId(3L);
        arrearsPayment.setStatus(4);

        when(paymentRepository.findByStatusInOrderByCreateTimeDesc(Arrays.asList(0, 2)))
                .thenReturn(Arrays.asList(unpaidPayment, partialPayment));

        List<Payment> pendingList = paymentService.findPendingForDoctor();

        assertNotNull(pendingList);
        assertEquals(2, pendingList.size());
        assertTrue(pendingList.stream().noneMatch(p -> p.getStatus() == 4),
                "待支付队列不应包含欠费状态的费用");
    }

    @Test
    @DisplayName("登记欠费后，费用出现在欠费视图中")
    void registerArrears_shouldAppearInArrearsView() {
        Payment arrearsPayment = new Payment();
        arrearsPayment.setId(3L);
        arrearsPayment.setStatus(4);
        arrearsPayment.setTotalAmount(new BigDecimal("50.00"));

        when(paymentRepository.findByStatusOrderByCreateTimeDesc(4))
                .thenReturn(List.of(arrearsPayment));

        List<Payment> arrearsList = paymentService.findArrearsForDoctor();

        assertNotNull(arrearsList);
        assertEquals(1, arrearsList.size());
        assertEquals(4, arrearsList.get(0).getStatus());
        assertEquals("欠费", arrearsList.get(0).getStatusText());
    }

    @Test
    @DisplayName("待支付状态的费用可以登记欠费")
    void registerArrears_fromUnpaidStatus_success() {
        when(paymentRepository.findById(1L)).thenReturn(Optional.of(unpaidPayment));
        when(paymentRepository.save(any(Payment.class))).thenAnswer(invocation -> invocation.getArgument(0));

        paymentService.registerArrears(1L, "待支付转欠费", testOperator);

        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepository).save(captor.capture());
        assertEquals(4, captor.getValue().getStatus());
        assertTrue(captor.getValue().getRemark().contains("欠费登记：待支付转欠费"));
        assertEquals(testOperator, captor.getValue().getOperator());
    }

    @Test
    @DisplayName("部分支付状态的费用可以登记欠费")
    void registerArrears_fromPartialPaidStatus_success() {
        when(paymentRepository.findById(2L)).thenReturn(Optional.of(partialPayment));
        when(paymentRepository.save(any(Payment.class))).thenAnswer(invocation -> invocation.getArgument(0));

        paymentService.registerArrears(2L, "部分支付转欠费", testOperator);

        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepository).save(captor.capture());
        assertEquals(4, captor.getValue().getStatus());
    }

    @Test
    @DisplayName("已支付的费用不能登记欠费")
    void registerArrears_alreadyPaid_throwException() {
        Payment paidPayment = new Payment();
        paidPayment.setId(3L);
        paidPayment.setStatus(1);
        paidPayment.setPaidAmount(new BigDecimal("100.00"));

        when(paymentRepository.findById(3L)).thenReturn(Optional.of(paidPayment));

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> paymentService.registerArrears(3L, "测试", testOperator));

        assertEquals("该缴费单已支付完成，无需登记欠费", ex.getMessage());
        verify(paymentRepository, never()).save(any());
    }

    @Test
    @DisplayName("已欠费的费用不能重复登记")
    void registerArrears_alreadyArrears_throwException() {
        Payment arrearsPayment = new Payment();
        arrearsPayment.setId(4L);
        arrearsPayment.setStatus(4);

        when(paymentRepository.findById(4L)).thenReturn(Optional.of(arrearsPayment));

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> paymentService.registerArrears(4L, "测试", testOperator));

        assertEquals("该缴费单已登记欠费，无需重复登记", ex.getMessage());
        verify(paymentRepository, never()).save(any());
    }

    @Test
    @DisplayName("欠费状态的费用可以缴费，全部付清后状态变为已支付")
    void pay_forArrearsFullPayment_becomePaid() {
        Payment arrearsPayment = new Payment();
        arrearsPayment.setId(5L);
        arrearsPayment.setStatus(4);
        arrearsPayment.setTotalAmount(new BigDecimal("100.00"));
        arrearsPayment.setPaidAmount(BigDecimal.ZERO);

        when(paymentRepository.findById(5L)).thenReturn(Optional.of(arrearsPayment));
        when(paymentRepository.save(any(Payment.class))).thenAnswer(invocation -> invocation.getArgument(0));

        paymentService.pay(5L, new BigDecimal("100.00"), 1, testOperator);

        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepository).save(captor.capture());
        assertEquals(1, captor.getValue().getStatus());
        assertEquals("已支付", captor.getValue().getStatusText());
    }

    @Test
    @DisplayName("欠费状态的费用可以部分缴费，缴费后状态变为部分支付")
    void pay_forArrearsPartialPayment_becomePartialPaid() {
        Payment arrearsPayment = new Payment();
        arrearsPayment.setId(6L);
        arrearsPayment.setStatus(4);
        arrearsPayment.setTotalAmount(new BigDecimal("100.00"));
        arrearsPayment.setPaidAmount(BigDecimal.ZERO);

        when(paymentRepository.findById(6L)).thenReturn(Optional.of(arrearsPayment));
        when(paymentRepository.save(any(Payment.class))).thenAnswer(invocation -> invocation.getArgument(0));

        paymentService.pay(6L, new BigDecimal("40.00"), 1, testOperator);

        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepository).save(captor.capture());
        assertEquals(2, captor.getValue().getStatus());
        assertEquals("部分支付", captor.getValue().getStatusText());
        assertEquals(new BigDecimal("40.00"), captor.getValue().getPaidAmount());
    }

    @Test
    @DisplayName("Payment 状态文本显示正确")
    void paymentStatusText_displayCorrect() {
        Payment p = new Payment();

        p.setStatus(0);
        assertEquals("待支付", p.getStatusText());

        p.setStatus(1);
        assertEquals("已支付", p.getStatusText());

        p.setStatus(2);
        assertEquals("部分支付", p.getStatusText());

        p.setStatus(3);
        assertEquals("已退款", p.getStatusText());

        p.setStatus(4);
        assertEquals("欠费", p.getStatusText());
    }
}
