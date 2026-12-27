package ua.obs.payroll.web;

import java.util.Map;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import ua.obs.payroll.domain.PayrollProblem;

@RestControllerAdvice
public class PayrollErrors {
    @ExceptionHandler(PayrollProblem.class)
    ResponseEntity<Map<String,String>> domain(PayrollProblem problem) { return error(problem.httpStatus(),problem.code()); }
    @ExceptionHandler({HttpMessageNotReadableException.class,MethodArgumentTypeMismatchException.class,MissingRequestHeaderException.class,MissingServletRequestParameterException.class,IllegalArgumentException.class})
    ResponseEntity<Map<String,String>> malformed(Exception exception) { return error(400,"INVALID_REQUEST"); }
    @ExceptionHandler({DataIntegrityViolationException.class,ObjectOptimisticLockingFailureException.class})
    ResponseEntity<Map<String,String>> conflict(Exception exception) { return error(409,"PAYROLL_CONFLICT"); }
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<Map<String,String>> tooLarge(Exception exception) { return error(413,"DOCUMENT_TOO_LARGE"); }
    private ResponseEntity<Map<String,String>> error(int status,String code) { return ResponseEntity.status(status).header("Cache-Control","no-store").body(Map.of("code",code)); }
}
