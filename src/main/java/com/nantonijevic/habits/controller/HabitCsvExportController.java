package com.nantonijevic.habits.controller;

import com.nantonijevic.habits.client.ClientContext;
import com.nantonijevic.habits.client.InvalidApiKeyException;
import com.nantonijevic.habits.client.ResolvedClientTier;
import com.nantonijevic.habits.domain.CompletionExportWindow;
import com.nantonijevic.habits.domain.InvalidCompletionExportWindowException;
import com.nantonijevic.habits.dto.ErrorResponse;
import com.nantonijevic.habits.service.HabitQueryService;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;

@RestController
@RequestMapping("/habits/export")
public class HabitCsvExportController {
    private final HabitQueryService habitQueryService;

    public HabitCsvExportController(HabitQueryService habitQueryService) {
        this.habitQueryService = habitQueryService;
    }

    @GetMapping
    public ResponseEntity<byte[]> export(
        @RequestParam(required = false) String from,
        @RequestParam(required = false) String to,
        @ResolvedClientTier ClientContext context
    ) {
        CompletionExportWindow window = CompletionExportWindow.parse(from, to);
        byte[] csv = habitQueryService.exportCompletions(context.clientId(), window);
        String filename = "habit-completions-" + window.from() + "_" + window.to() + ".csv";
        return ResponseEntity.ok()
            .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
            .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(filename).build().toString())
            .body(csv);
    }

    @ExceptionHandler(InvalidCompletionExportWindowException.class)
    public ResponseEntity<ErrorResponse> invalidWindow(InvalidCompletionExportWindowException exception) {
        return ResponseEntity.badRequest().contentType(MediaType.APPLICATION_JSON)
            .body(new ErrorResponse(exception.getMessage()));
    }

    @ExceptionHandler(InvalidApiKeyException.class)
    public ResponseEntity<ErrorResponse> unauthorized(InvalidApiKeyException exception) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).contentType(MediaType.APPLICATION_JSON)
            .body(new ErrorResponse(exception.getMessage()));
    }
}
