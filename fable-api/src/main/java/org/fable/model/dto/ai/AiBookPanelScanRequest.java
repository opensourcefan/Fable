package org.fable.model.dto.ai;

import lombok.Data;

import java.util.List;

@Data
public class AiBookPanelScanRequest {
    private List<Long> bookIds;
    private boolean rescan;
}
