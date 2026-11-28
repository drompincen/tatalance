package com.tatalance.agent;

import com.tatalance.invoice.Invoice;
import com.tatalance.invoice.InvoiceController;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
public class CreateInvoiceAction implements ApprovalAction {
    public static final String NAME = "create_invoice";

    private final InvoiceController invoices;

    public CreateInvoiceAction(InvoiceController invoices) {
        this.invoices = invoices;
    }

    @Override
    public String name() { return NAME; }

    @Override
    public String execute(Map<String, Object> args) {
        Invoice inv = invoices.create(Map.of("rideId", String.valueOf(args.get("rideId"))));
        return "Created invoice " + inv.getInvoiceNumber() + " for " + inv.getClientName() + ", total $" + inv.getTotal()
                + " (id " + inv.getId() + ")";
    }
}
