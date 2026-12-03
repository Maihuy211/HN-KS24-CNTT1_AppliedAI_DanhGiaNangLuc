package vn.rikkei.libra;

import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import vn.rikkei.libra.book.Book;
import vn.rikkei.libra.book.BookRepository;
import vn.rikkei.libra.loan.Loan;
import vn.rikkei.libra.loan.LoanRepository;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class LibraryApiTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private BookRepository bookRepository;

    @Autowired
    private LoanRepository loanRepository;

    @Test
    void searchBooksByKeywordCaseInsensitiveTitleAndAuthor() throws Exception {
        mvc.perform(get("/api/books").param("keyword", "holmes"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.content[0].title").value("Sherlock Holmes Toàn Tập"));

        mvc.perform(get("/api/books").param("keyword", "hawking"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(2)))
                .andExpect(jsonPath("$.content[*].author", hasItem("Stephen Hawking")));
    }

    @Test
    void borrowSetsDueDatePlus14DaysAndReturnIncrementsAvailableCopies() throws Exception {
        LocalDate today = LocalDate.now();
        Book beforeBorrow = bookRepository.findById(1L).orElseThrow();
        int initialAvailable = beforeBorrow.getAvailableCopies();

        mvc.perform(post("/api/loans")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookId\": 1, \"readerEmail\": \"test@example.com\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.borrowedAt").value(today.toString()))
                .andExpect(jsonPath("$.dueDate").value(today.plusDays(14).toString()));

        mvc.perform(get("/api/books/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableCopies").value(initialAvailable - 1));

        mvc.perform(post("/api/loans/1/return"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.returnedAt").value(today.toString()));

        mvc.perform(get("/api/books/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableCopies").value(initialAvailable));
    }

    @Test
    void renewLoanSuccessAndLimitAndDueTodayAllowed() throws Exception {
        LocalDate today = LocalDate.now();
        Book book = bookRepository.findById(1L).orElseThrow();
        Loan loanDueToday = new Loan();
        loanDueToday.setBook(book);
        loanDueToday.setReaderEmail("due.today@example.com");
        loanDueToday.setBorrowedAt(today.minusDays(14));
        loanDueToday.setDueDate(today);
        loanDueToday.setRenewCount(0);
        loanDueToday = loanRepository.save(loanDueToday);

        // Lần 1: hạn hôm nay vẫn gia hạn được (+7 ngày)
        mvc.perform(post("/api/loans/{id}/renew", loanDueToday.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dueDate").value(today.plusDays(7).toString()))
                .andExpect(jsonPath("$.renewCount").value(1));

        // Lần 2: gia hạn tiếp (+7 ngày)
        mvc.perform(post("/api/loans/{id}/renew", loanDueToday.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dueDate").value(today.plusDays(14).toString()))
                .andExpect(jsonPath("$.renewCount").value(2));

        // Lần 3: vượt giới hạn 2 lần -> 409 RENEW_LIMIT
        mvc.perform(post("/api/loans/{id}/renew", loanDueToday.getId()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("RENEW_LIMIT"));
    }

    @Test
    void renewLoanErrorsNotFoundAlreadyReturnedOverdue() throws Exception {
        mvc.perform(post("/api/loans/99999/renew"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));

        // id=3 trong data.sql đã trả
        mvc.perform(post("/api/loans/3/renew"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("ALREADY_RETURNED"));

        // id=2 trong data.sql đang quá hạn 6 ngày
        mvc.perform(post("/api/loans/2/renew"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("OVERDUE"));
    }

    @Test
    void readerLoansFilterStatusAndLateFeeAndEmpty() throws Exception {
        // Bạn đọc chưa mượn lần nào -> 200 mảng rỗng
        mvc.perform(get("/api/readers/nobody@example.com/loans"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));

        // Status lạ -> 400 BAD_REQUEST
        mvc.perform(get("/api/readers/an.nguyen@example.com/loans").param("status", "UNKNOWN"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("BAD_REQUEST"));

        // Lọc OVERDUE của an.nguyen@example.com: id=2, quá hạn 6 ngày, phí 30000
        mvc.perform(get("/api/readers/an.nguyen@example.com/loans").param("status", "OVERDUE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(2))
                .andExpect(jsonPath("$[0].status").value("OVERDUE"))
                .andExpect(jsonPath("$[0].overdueDays").value(6))
                .andExpect(jsonPath("$[0].lateFee").value(30000));

        // Lọc RETURNED của binh.tran@example.com: id=3, trả muộn 4 ngày, phí 20000
        mvc.perform(get("/api/readers/binh.tran@example.com/loans").param("status", "RETURNED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(3))
                .andExpect(jsonPath("$[0].status").value("RETURNED"))
                .andExpect(jsonPath("$[0].overdueDays").value(4))
                .andExpect(jsonPath("$[0].lateFee").value(20000));

        // Tất cả lượt mượn của an.nguyen@example.com sắp xếp theo dueDate tăng dần (id=2 trước id=1)
        mvc.perform(get("/api/readers/an.nguyen@example.com/loans"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].id").value(2))
                .andExpect(jsonPath("$[1].id").value(1))
                .andExpect(jsonPath("$[1].status").value("ACTIVE"))
                .andExpect(jsonPath("$[1].overdueDays").value(0))
                .andExpect(jsonPath("$[1].lateFee").value(0))
                .andExpect(jsonPath("$[0].overdueDays", greaterThan(0)));
    }
}
