package com.clinic.service;

import com.clinic.entity.Payment;
import com.clinic.entity.User;
import com.clinic.repository.PaymentRepository;
import com.clinic.repository.PrescriptionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PaymentServiceTest {

    @Mock
    private PaymentRepository paymentRepository;

    @Mock
    private PrescriptionRepository prescriptionRepository;

    @InjectMocks
    private PaymentService paymentService;

    private Payment payment;
    private User operator;

    @BeforeEach
    void setUp() {
        operator = new User();
        operator.setId(1L);
        operator.setRealName("张医生");

        payment = new Payment();
        payment.setId(100L);
        payment.setPaymentNo("PAY20260610001");
        payment.setFeeType(2);
        payment.setTotalAmount(new BigDecimal("80.00"));
        payment.setPaidAmount(BigDecimal.ZERO);
        payment.setStatus(0);
    }

    @Nested
    @DisplayName("registerArrears - 欠费登记")
    class RegisterArrearsTests {

        @Test
        @DisplayName("待支付(status=0)登记欠费后，状态应变为欠费(status=4)")
        void arrearsFromPending_shouldChangeStatusToFour() {
            when(paymentRepository.findById(100L)).thenReturn(Optional.of(payment));

            paymentService.registerArrears(100L, "病人申请分期付款", operator);

            assertEquals(4, payment.getStatus(),
                    "待支付的缴费单登记欠费后，status 应从 0 变为 4（欠费）");
            verify(paymentRepository).save(payment);
        }

        @Test
        @DisplayName("待支付(status=0)登记欠费后，欠费视图应能查到该记录")
        void arrearsFromPending_shouldAppearInArrearsView() {
            when(paymentRepository.findById(100L)).thenReturn(Optional.of(payment));

            paymentService.registerArrears(100L, "下次复诊补缴", operator);

            assertEquals(4, payment.getStatus(),
                    "欠费视图 findArrearsForDoctor 查询 status=4，登记后 status 必须为 4");
        }

        @Test
        @DisplayName("待支付(status=0)登记欠费后，不应出现在待支付队列")
        void arrearsFromPending_shouldBeRemovedFromPendingQueue() {
            when(paymentRepository.findById(100L)).thenReturn(Optional.of(payment));

            paymentService.registerArrears(100L, "暂无现金", operator);

            assertEquals(4, payment.getStatus(),
                    "登记欠费后 status=4，待支付队列 findPendingForDoctor 查 status IN (0,2)，不会包含该记录");
        }

        @Test
        @DisplayName("部分支付(status=2)登记欠费后，状态应变为欠费(status=4)")
        void arrearsFromPartialPaid_shouldChangeStatusToFour() {
            payment.setStatus(2);
            payment.setPaidAmount(new BigDecimal("30.00"));
            when(paymentRepository.findById(100L)).thenReturn(Optional.of(payment));

            paymentService.registerArrears(100L, "补缴剩余费用", operator);

            assertEquals(4, payment.getStatus(),
                    "部分支付的缴费单登记欠费后，status 应变为 4（欠费）");
            verify(paymentRepository).save(payment);
        }

        @Test
        @DisplayName("已支付(status=1)的缴费单不允许登记欠费")
        void arrearsFromPaid_shouldThrow() {
            payment.setStatus(1);
            payment.setPaidAmount(new BigDecimal("80.00"));
            when(paymentRepository.findById(100L)).thenReturn(Optional.of(payment));

            IllegalStateException ex = assertThrows(IllegalStateException.class,
                    () -> paymentService.registerArrears(100L, "尝试登记", operator));

            assertTrue(ex.getMessage().contains("已支付完成"),
                    "已支付的缴费单登记欠费应抛出包含'已支付完成'的异常");
            verify(paymentRepository, never()).save(any());
        }

        @Test
        @DisplayName("已退款(status=3)的缴费单不允许登记欠费")
        void arrearsFromRefunded_shouldThrow() {
            payment.setStatus(3);
            when(paymentRepository.findById(100L)).thenReturn(Optional.of(payment));

            IllegalStateException ex = assertThrows(IllegalStateException.class,
                    () -> paymentService.registerArrears(100L, "尝试登记", operator));

            assertTrue(ex.getMessage().contains("已退款"),
                    "已退款的缴费单登记欠费应抛出包含'已退款'的异常");
            verify(paymentRepository, never()).save(any());
        }

        @Test
        @DisplayName("欠费(status=4)不允许重复登记欠费")
        void arrearsFromArrears_shouldThrow() {
            payment.setStatus(4);
            when(paymentRepository.findById(100L)).thenReturn(Optional.of(payment));

            IllegalStateException ex = assertThrows(IllegalStateException.class,
                    () -> paymentService.registerArrears(100L, "重复登记", operator));

            assertTrue(ex.getMessage().contains("已登记欠费"),
                    "欠费状态的缴费单再次登记应抛出包含'已登记欠费'的异常");
            verify(paymentRepository, never()).save(any());
        }

        @Test
        @DisplayName("登记欠费后备注应追加欠费说明")
        void arrears_shouldAppendRemark() {
            when(paymentRepository.findById(100L)).thenReturn(Optional.of(payment));

            paymentService.registerArrears(100L, "病人暂无现金", operator);

            assertTrue(payment.getRemark().contains("欠费登记：病人暂无现金"),
                    "登记欠费后备注应包含欠费说明");
        }

        @Test
        @DisplayName("登记欠费后操作人应被记录")
        void arrears_shouldSetOperator() {
            when(paymentRepository.findById(100L)).thenReturn(Optional.of(payment));

            paymentService.registerArrears(100L, "欠费说明", operator);

            assertEquals(operator, payment.getOperator(),
                    "登记欠费后操作人应为传入的 operator");
        }
    }

    @Nested
    @DisplayName("pay - 缴费录入（与欠费状态联动）")
    class PayAfterArrearsTests {

        @Test
        @DisplayName("欠费状态(status=4)的缴费单，全额补缴后状态变为已支付(status=1)")
        void payFull_afterArrears_shouldBePaid() {
            payment.setStatus(4);
            payment.setPaidAmount(new BigDecimal("30.00"));
            when(paymentRepository.findById(100L)).thenReturn(Optional.of(payment));

            paymentService.pay(100L, new BigDecimal("50.00"), 1, operator);

            assertEquals(1, payment.getStatus(),
                    "欠费状态全额补缴后 status 应变为 1（已支付）");
            assertEquals(0, new BigDecimal("80.00").compareTo(payment.getPaidAmount()),
                    "实付金额应为 80.00");
        }

        @Test
        @DisplayName("欠费状态(status=4)的缴费单，部分补缴后状态变为部分支付(status=2)")
        void payPartial_afterArrears_shouldBePartial() {
            payment.setStatus(4);
            payment.setPaidAmount(new BigDecimal("30.00"));
            when(paymentRepository.findById(100L)).thenReturn(Optional.of(payment));

            paymentService.pay(100L, new BigDecimal("20.00"), 1, operator);

            assertEquals(2, payment.getStatus(),
                    "欠费状态部分补缴后 status 应变为 2（部分支付）");
            assertEquals(0, new BigDecimal("50.00").compareTo(payment.getPaidAmount()),
                    "实付金额应为 50.00");
        }

        @Test
        @DisplayName("欠费状态(status=4)未付过款的缴费单，全额补缴后状态变为已支付(status=1)")
        void payFullFromZero_afterArrears_shouldBePaid() {
            payment.setStatus(4);
            when(paymentRepository.findById(100L)).thenReturn(Optional.of(payment));

            paymentService.pay(100L, new BigDecimal("80.00"), 1, operator);

            assertEquals(1, payment.getStatus(),
                    "欠费状态全额补缴后 status 应变为 1（已支付）");
        }
    }
}
