package org.booklore.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.booklore.config.security.annotation.CheckBookAccess;
import org.booklore.model.dto.moonsync.MoonBookLink;
import org.booklore.model.dto.moonsync.MoonConnectionTestResult;
import org.booklore.model.dto.moonsync.MoonLinkOverview;
import org.booklore.model.dto.moonsync.MoonSyncSettingsResponse;
import org.booklore.model.dto.settings.MoonSyncSettings;
import org.booklore.service.moonsync.MoonSyncService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "Moon+ Sync", description = "Endpoints for syncing with Moon+ Reader through its Google Drive folder")
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/moon-sync")
public class MoonSyncController {

    private final MoonSyncService moonSyncService;

    @Operation(summary = "Get the Moon+ sync settings")
    @PreAuthorize("@securityUtil.isAdmin()")
    @GetMapping("/settings")
    public MoonSyncSettingsResponse getSettings() {
        return moonSyncService.settings();
    }

    @Operation(summary = "Save the Moon+ sync settings", description = "Turning sync on, or changing the connection, also links Moon+'s books.")
    @PreAuthorize("@securityUtil.isAdmin()")
    @PutMapping("/settings")
    public MoonSyncSettingsResponse saveSettings(@RequestBody @Valid MoonSyncSettings settings) {
        return moonSyncService.saveSettings(settings);
    }

    @Operation(summary = "Test a connection to Moon+'s Drive folder", description = "The connection needn't be saved. Nothing is written.")
    @PreAuthorize("@securityUtil.isAdmin()")
    @PostMapping("/connection-test")
    public MoonConnectionTestResult testConnection(@RequestBody MoonSyncSettings.Connection connection) {
        return moonSyncService.testConnection(connection);
    }

    @Operation(summary = "List the books linked to Moon+, and Moon+'s books that aren't")
    @PreAuthorize("@securityUtil.isAdmin()")
    @GetMapping("/links")
    public MoonLinkOverview getLinks() {
        return moonSyncService.links();
    }

    @Operation(summary = "Get a book's links to Moon+", description = "One entry per file Moon+ can sync; none while sync is off, or for users it isn't linked to.")
    @CheckBookAccess(bookIdParam = "bookId")
    @GetMapping("/books/{bookId}/links")
    public List<MoonBookLink> getBookLinks(@Parameter(description = "ID of the book") @PathVariable long bookId) {
        return moonSyncService.linksOf(bookId);
    }
}
