package com.nantonijevic.habits.exception;

import com.nantonijevic.habits.client.InvalidApiKeyException;
import com.nantonijevic.habits.domain.HabitLimitReachedException;
import com.nantonijevic.habits.domain.HabitNotFoundException;
import com.nantonijevic.habits.domain.HabitSkipInUseException;
import com.nantonijevic.habits.domain.HabitSkipNotFoundException;
import com.nantonijevic.habits.domain.HabitVersionConflictException;
import com.nantonijevic.habits.domain.InvalidHabitStateException;
import com.nantonijevic.habits.domain.HabitSkipAlreadyUsedException;
import com.nantonijevic.habits.dto.ErrorResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.stream.Collectors;

@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(HabitLimitReachedException.class)
    @ResponseStatus(HttpStatus.UNPROCESSABLE_ENTITY)
    public ErrorResponse handle(HabitLimitReachedException exception) {
        return new ErrorResponse(exception.getMessage());
    }

    @ExceptionHandler(HabitNotFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public ErrorResponse handle(HabitNotFoundException e) {
        return new ErrorResponse(e.getMessage());
    }

    @ExceptionHandler(InvalidHabitStateException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ErrorResponse handle(InvalidHabitStateException e) {
        return new ErrorResponse(e.getMessage());
    }

    @ExceptionHandler(HabitVersionConflictException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public ErrorResponse handle(HabitVersionConflictException e) {
        return new ErrorResponse(e.getMessage());
    }

    @ExceptionHandler(
        HabitSkipInUseException.class
    )
    @ResponseStatus(HttpStatus.CONFLICT)
    public ErrorResponse handle(
        HabitSkipInUseException exception
    ) {
        return new ErrorResponse(
            exception.getMessage()
        );
    }

    @ExceptionHandler(
        HabitSkipNotFoundException.class
    )
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public ErrorResponse handle(
        HabitSkipNotFoundException exception
    ) {
        return new ErrorResponse(
            exception.getMessage()
        );
    }

    @ExceptionHandler(
        HabitSkipAlreadyUsedException.class
    )
    @ResponseStatus(HttpStatus.CONFLICT)
    public ErrorResponse handle(
        HabitSkipAlreadyUsedException exception
    ) {
        return new ErrorResponse(
            exception.getMessage()
        );
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ErrorResponse handle(MethodArgumentNotValidException e) {
        String message = e.getBindingResult()
                .getFieldErrors()
                .stream()
                .map(fe -> fe.getField() + " " + fe.getDefaultMessage())
                .collect(Collectors.joining(", "));
        return new ErrorResponse(message);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ErrorResponse handle(HttpMessageNotReadableException e) {
        return new ErrorResponse("Malformed or missing request body");
    }

    @ExceptionHandler(InvalidDateRangeException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ErrorResponse handleInvalidDateRange(InvalidDateRangeException ex) {
        return new ErrorResponse(ex.getMessage());
    }

    @ExceptionHandler(InvalidApiKeyException.class)
    @ResponseStatus(HttpStatus.UNAUTHORIZED)
    public ErrorResponse handle(
        InvalidApiKeyException exception
    ) {
        return new ErrorResponse(exception.getMessage());
    }
}
